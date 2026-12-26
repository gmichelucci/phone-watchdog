package com.gmichelucci.phonewatchdog

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captura sob demanda via Camera2 nativo:
 * abre a camera frontal -> aquece exposicao automatica (~450ms) -> salva JPEG -> fecha tudo.
 * Evita que o Android desconecte uma sessao parada em segundo plano e nunca trava em deadlock.
 */
class BackgroundCameraCapture(private val context: Context) {

    data class CameraInfo(val id: String, val label: String, val sensorOrientation: Int)

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val workerThread = HandlerThread("WatchdogCamera2").apply { start() }
    private val workerHandler = Handler(workerThread.looper)

    fun detectPreferredCamera(): CameraInfo? {
        return try {
            var backFallback: CameraInfo? = null
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    return CameraInfo(id, "Câmera frontal", orientation)
                }
                if (facing == CameraCharacteristics.LENS_FACING_BACK && backFallback == null) {
                    backFallback = CameraInfo(id, "Câmera traseira", orientation)
                }
            }
            backFallback
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    fun captureSinglePhoto(
        outFile: File,
        onSuccess: (File) -> Unit,
        onError: (String) -> Unit
    ) {
        val camInfo = detectPreferredCamera()
        if (camInfo == null) {
            onError("Nenhuma câmera encontrada")
            return
        }

        val finished = AtomicBoolean(false)
        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var imageReader: ImageReader? = null
        var dummyTexture: SurfaceTexture? = null
        var previewSurface: Surface? = null

        fun cleanup() {
            try { captureSession?.close() } catch (_: Exception) {}
            try { cameraDevice?.close() } catch (_: Exception) {}
            try { imageReader?.close() } catch (_: Exception) {}
            try { previewSurface?.release() } catch (_: Exception) {}
            try { dummyTexture?.release() } catch (_: Exception) {}
            captureSession = null
            cameraDevice = null
            imageReader = null
            previewSurface = null
            dummyTexture = null
        }

        fun fail(reason: String) {
            if (!finished.compareAndSet(false, true)) return
            workerHandler.removeCallbacksAndMessages(null)
            cleanup()
            onError(reason)
        }

        fun succeed() {
            if (!finished.compareAndSet(false, true)) return
            workerHandler.removeCallbacksAndMessages(null)
            cleanup()
            onSuccess(outFile)
        }

        // Timeout duro de 7 segundos para nunca travar em segundo plano
        workerHandler.postDelayed({ fail("Tempo limite ao acessar a câmera") }, 7000L)

        workerHandler.post {
            try {
                val chars = cameraManager.getCameraCharacteristics(camInfo.id)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG) ?: arrayOf(Size(640, 480))
                val chosen = jpegSizes
                    .filter { it.width <= 1280 && it.height <= 960 }
                    .maxByOrNull { it.width * it.height }
                    ?: jpegSizes.minByOrNull { it.width * it.height }
                    ?: Size(640, 480)

                val reader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.JPEG, 2)
                imageReader = reader
                reader.setOnImageAvailableListener({ r ->
                    var image = r.acquireLatestImage()
                    if (image == null) return@setOnImageAvailableListener
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        outFile.parentFile?.mkdirs()
                        outFile.writeBytes(bytes)
                        succeed()
                    } catch (e: Exception) {
                        fail("Erro ao gravar JPEG: ${e.message}")
                    } finally {
                        try { image.close() } catch (_: Exception) {}
                    }
                }, workerHandler)

                val tex = SurfaceTexture(10).apply { setDefaultBufferSize(320, 240) }
                dummyTexture = tex
                val prevSurf = Surface(tex)
                previewSurface = prevSurf

                cameraManager.openCamera(camInfo.id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (finished.get()) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        try {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                listOf(prevSurf, reader.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        if (finished.get()) return
                                        captureSession = session
                                        try {
                                            // Aquece AE/AWB no preview invisivel por 450ms para a foto nao sair preta
                                            val previewReq = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(prevSurf)
                                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                                            }.build()
                                            session.setRepeatingRequest(previewReq, null, workerHandler)

                                            workerHandler.postDelayed({
                                                if (finished.get()) return@postDelayed
                                                try {
                                                    val stillReq = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                                        addTarget(reader.surface)
                                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                        set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                                                        set(CaptureRequest.JPEG_ORIENTATION, camInfo.sensorOrientation)
                                                        set(CaptureRequest.JPEG_QUALITY, 85.toByte())
                                                    }.build()
                                                    session.stopRepeating()
                                                    session.capture(stillReq, null, workerHandler)
                                                } catch (e: Exception) {
                                                    fail("Falha no disparo: ${e.message}")
                                                }
                                            }, 450L)
                                        } catch (e: Exception) {
                                            fail("Falha ao iniciar preview: ${e.message}")
                                        }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        fail("Falha ao configurar sessão de câmera")
                                    }
                                },
                                workerHandler
                            )
                        } catch (e: Exception) {
                            fail("Erro na sessão de câmera: ${e.message}")
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        fail("Câmera desconectada pelo sistema")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        fail("Erro de hardware/política da câmera (código $error)")
                    }
                }, workerHandler)
            } catch (e: Exception) {
                fail("Não foi possível abrir a câmera: ${e.message}")
            }
        }
    }

    fun release() {
        workerHandler.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
    }
}
