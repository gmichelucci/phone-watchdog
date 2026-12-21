package com.gmichelucci.phonewatchdog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class WatchdogService : LifecycleService(), SensorEventListener {

    companion object {
        const val ACTION_START = "com.gmichelucci.phonewatchdog.START"
        const val ACTION_STOP = "com.gmichelucci.phonewatchdog.STOP"
        const val EXTRA_GRACE = "grace_seconds"
        const val EXTRA_COOLDOWN = "cooldown_seconds"

        private const val CHANNEL_ID = "phone_watchdog_channel"
        private const val NOTIF_ID = 1001
        private const val MOTION_THRESHOLD = 2.2f
        private const val MOTION_LOG_COOLDOWN_MS = 6000L
        private const val IDLE_GAP_MS = 20_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var sensorManager: SensorManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var activeCameraLabel = "Câmera frontal"

    private var isArmed = false
    private var isUsingRawAccel = false
    private val gravity = FloatArray(3)
    private var gravityInitialized = false

    private var graceRemaining = 5
    private var cooldownSeconds = 5

    private var sessionStartMs = 0L
    private var sessionEvents = 0
    private var sessionPhotos = 0
    private var firstActivityMs: Long? = null
    private var lastActivityMs: Long? = null
    private var lastMotionLogMs = 0L
    private var lastPhotoMs = 0L
    private val triggersSeen = LinkedHashSet<String>()
    private val isCapturing = AtomicBoolean(false)
    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isArmed) return
            val now = System.currentTimeMillis()
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    recordEvent(now, "Tela acesa", WatchdogNarrator.describeScreenOn(now))
                    triggerPhotoCapture(now)
                }
                Intent.ACTION_USER_PRESENT -> {
                    recordEvent(now, "Desbloqueio do aparelho", WatchdogNarrator.describeUnlocked(now))
                    triggerPhotoCapture(now)
                }
            }
        }
    }

    private val countdownRunnable = object : Runnable {
        override fun run() {
            if (graceRemaining > 0) {
                WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.COUNTDOWN, graceRemaining, activeCameraLabel))
                updateNotification("Iniciando em ${graceRemaining}s... afaste-se do celular")
                graceRemaining--
                handler.postDelayed(this, 1000L)
            } else {
                armMonitoring()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        cameraExecutor = Executors.newSingleThreadExecutor()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndSummarize()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val grace = intent.getIntExtra(EXTRA_GRACE, 5).coerceIn(0, 120)
                cooldownSeconds = intent.getIntExtra(EXTRA_COOLDOWN, 5).coerceIn(1, 300)
                startWatchdog(grace)
            }
        }
        return START_STICKY
    }

    private fun startWatchdog(graceSeconds: Int) {
        handler.removeCallbacks(countdownRunnable)
        isArmed = false

        val notif = buildNotification("Preparando monitoramento...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        acquireWakeLock()
        bindCamera()

        graceRemaining = graceSeconds
        if (graceRemaining > 0) {
            handler.post(countdownRunnable)
        } else {
            armMonitoring()
        }
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val selector = when {
                    provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> {
                        activeCameraLabel = "Câmera frontal"
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                    provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> {
                        activeCameraLabel = "Câmera traseira"
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    else -> {
                        activeCameraLabel = "Sem câmera"
                        null
                    }
                }

                if (selector != null) {
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                    provider.unbindAll()
                    provider.bindToLifecycle(this, selector, capture)
                    imageCapture = capture
                }
            } catch (e: Exception) {
                WatchdogStore.appendLog(this, "[AVISO] Não foi possível inicializar a câmera: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun armMonitoring() {
        sessionStartMs = System.currentTimeMillis()
        sessionEvents = 0
        sessionPhotos = 0
        firstActivityMs = null
        lastActivityMs = null
        lastMotionLogMs = 0L
        lastPhotoMs = 0L
        triggersSeen.clear()
        gravityInitialized = false
        isArmed = true

        val linear = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        if (linear != null) {
            isUsingRawAccel = false
            sensorManager.registerListener(this, linear, SensorManager.SENSOR_DELAY_NORMAL)
        } else {
            val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (accel != null) {
                isUsingRawAccel = true
                sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
            receiverRegistered = true
        }

        WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.MONITORING, 0, activeCameraLabel))
        updateNotification("Monitoramento ativo (movimento + tela)")
        WatchdogStore.appendLog(this, WatchdogNarrator.describeStart(sessionStartMs, activeCameraLabel))
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!isArmed || event == null) return

        val lx: Float
        val ly: Float
        val lz: Float
        if (isUsingRawAccel) {
            val alpha = 0.8f
            if (!gravityInitialized) {
                gravity[0] = event.values[0]
                gravity[1] = event.values[1]
                gravity[2] = event.values[2]
                gravityInitialized = true
                return
            }
            gravity[0] = alpha * gravity[0] + (1f - alpha) * event.values[0]
            gravity[1] = alpha * gravity[1] + (1f - alpha) * event.values[1]
            gravity[2] = alpha * gravity[2] + (1f - alpha) * event.values[2]
            lx = event.values[0] - gravity[0]
            ly = event.values[1] - gravity[1]
            lz = event.values[2] - gravity[2]
        } else {
            lx = event.values[0]
            ly = event.values[1]
            lz = event.values[2]
        }

        val magnitude = sqrt(lx * lx + ly * ly + lz * lz)
        if (!WatchdogNarrator.shouldTriggerMotion(magnitude, MOTION_THRESHOLD)) return

        val now = System.currentTimeMillis()
        val wokeFromIdle = lastActivityMs == null || (now - (lastActivityMs ?: 0L)) >= IDLE_GAP_MS
        if (wokeFromIdle || (now - lastMotionLogMs) >= MOTION_LOG_COOLDOWN_MS) {
            lastMotionLogMs = now
            recordEvent(now, "Movimento físico", WatchdogNarrator.describeMotion(now, wokeFromIdle))
        }
        triggerPhotoCapture(now)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun recordEvent(timeMs: Long, triggerLabel: String, narrativeLine: String) {
        sessionEvents++
        if (firstActivityMs == null) firstActivityMs = timeMs
        lastActivityMs = timeMs
        triggersSeen.add(triggerLabel)
        WatchdogStore.appendLog(this, narrativeLine)
    }

    private fun triggerPhotoCapture(nowMs: Long) {
        val capture = imageCapture ?: return
        if (!WatchdogNarrator.canTakePhoto(nowMs, lastPhotoMs, cooldownSeconds)) return
        if (!isCapturing.compareAndSet(false, true)) return

        lastPhotoMs = nowMs
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date(nowMs))
        val outFile = File(WatchdogStore.getPhotosDir(this), "foto_$ts.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()

        capture.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturing.set(false)
                    if (outFile.exists() && outFile.length() > 0L) {
                        sessionPhotos++
                        WatchdogStore.appendLog(
                            this@WatchdogService,
                            WatchdogNarrator.describePhoto(System.currentTimeMillis(), outFile.name)
                        )
                        WatchdogStore.notifyPhotoSaved(outFile)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing.set(false)
                    WatchdogStore.appendLog(
                        this@WatchdogService,
                        "[AVISO] Falha ao capturar foto: ${exception.message}"
                    )
                }
            }
        )
    }

    private fun stopAndSummarize() {
        handler.removeCallbacks(countdownRunnable)
        val wasArmed = isArmed
        isArmed = false

        sensorManager.unregisterListener(this)
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }

        try { cameraProvider?.unbindAll() } catch (_: Exception) {}
        imageCapture = null
        releaseWakeLock()

        if (wasArmed) {
            val summary = WatchdogNarrator.buildSessionSummary(
                startedAtMs = sessionStartMs,
                endedAtMs = System.currentTimeMillis(),
                totalEvents = sessionEvents,
                totalPhotos = sessionPhotos,
                firstActivityMs = firstActivityMs,
                lastActivityMs = lastActivityMs,
                triggersSeen = triggersSeen.toList()
            )
            WatchdogStore.appendLog(this, summary + "\n")
        }

        WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.STOPPED, 0, activeCameraLabel))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(countdownRunnable)
        sensorManager.unregisterListener(this)
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        try { cameraProvider?.unbindAll() } catch (_: Exception) {}
        releaseWakeLock()
        cameraExecutor.shutdownNow()
        if (WatchdogStore.snapshot.state != WatchdogState.STOPPED) {
            WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.STOPPED, 0, activeCameraLabel))
        }
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        // Mantem sensores e receiver responsivos durante a noite (maximo 12h por seguranca)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneWatchdog::MonitorLock").apply {
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Phone Watchdog",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantém o monitoramento físico e a câmera ativos em segundo plano"
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WatchdogService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Phone Watchdog")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "Encerrar", stopPi)
            .build()
    }

    private fun updateNotification(content: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(content))
    }
}
