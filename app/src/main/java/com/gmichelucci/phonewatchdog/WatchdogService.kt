package com.gmichelucci.phonewatchdog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class WatchdogService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START = "com.gmichelucci.phonewatchdog.START"
        const val ACTION_STOP = "com.gmichelucci.phonewatchdog.STOP"
        const val EXTRA_GRACE = "grace_seconds"
        const val EXTRA_COOLDOWN = "cooldown_seconds"

        private const val CHANNEL_ID = "phone_watchdog_channel"
        private const val NOTIF_ID = 1001
        private const val MOTION_THRESHOLD = 1.4f
        private const val MOTION_LOG_COOLDOWN_MS = 6000L
        private const val IDLE_GAP_MS = 20_000L

        @Volatile
        private var activeInstance: WatchdogService? = null

        fun onAccessibilityTrigger(kind: String, appName: String, detail: String, isPassword: Boolean) {
            activeInstance?.handleAccessibilityEvent(kind, appName, detail, isPassword)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var sensorManager: SensorManager
    private lateinit var powerManager: PowerManager
    private lateinit var cameraCapture: BackgroundCameraCapture

    private var wakeLock: PowerManager.WakeLock? = null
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
    private val appsSeen = LinkedHashSet<String>()
    private val isCapturing = AtomicBoolean(false)
    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isArmed) return
            val now = System.currentTimeMillis()
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    recordEvent(now, "Tela acesa", null, WatchdogNarrator.describeScreenOn(now))
                    // Pequeno atraso de 350ms evita conflito com desbloqueio facial logo ao acender a tela
                    handler.postDelayed({ triggerPhotoCapture(System.currentTimeMillis(), allowRetry = true) }, 350L)
                }
                Intent.ACTION_USER_PRESENT -> {
                    recordEvent(now, "Desbloqueio do aparelho", null, WatchdogNarrator.describeUnlocked(now))
                    handler.postDelayed({ triggerPhotoCapture(System.currentTimeMillis(), allowRetry = true) }, 250L)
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        cameraCapture = BackgroundCameraCapture(this)
        activeCameraLabel = cameraCapture.detectPreferredCamera()?.label ?: "Sem câmera"
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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

        graceRemaining = graceSeconds
        if (graceRemaining > 0) {
            handler.post(countdownRunnable)
        } else {
            armMonitoring()
        }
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
        appsSeen.clear()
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
            // RECEIVER_EXPORTED garante entrega dos broadcasts de tela em todos os Android 13/14/15
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            receiverRegistered = true
        }

        WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.MONITORING, 0, activeCameraLabel))
        updateNotification("Monitoramento ativo em segundo plano")
        WatchdogStore.appendLog(this, WatchdogNarrator.describeStart(sessionStartMs, activeCameraLabel))
    }

    private fun handleAccessibilityEvent(kind: String, appName: String, detail: String, isPassword: Boolean) {
        if (!isArmed) return
        val now = System.currentTimeMillis()
        val line = when (kind) {
            "app" -> WatchdogNarrator.describeAppOpened(now, appName)
            "click" -> WatchdogNarrator.describeClick(now, appName, detail)
            "scroll" -> WatchdogNarrator.describeScroll(now, appName)
            "type" -> WatchdogNarrator.describeTyping(now, appName, detail, isPassword)
            else -> return
        }
        val triggerLabel = when (kind) {
            "app" -> "Abertura de app"
            "click" -> "Toque na tela"
            "scroll" -> "Rolagem de tela"
            else -> "Digitação"
        }
        recordEvent(now, triggerLabel, appName, line)
        triggerPhotoCapture(now, allowRetry = false)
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
            recordEvent(now, "Movimento físico", null, WatchdogNarrator.describeMotion(now, wokeFromIdle))
        }
        triggerPhotoCapture(now, allowRetry = false)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun recordEvent(timeMs: Long, triggerLabel: String, appName: String?, narrativeLine: String) {
        sessionEvents++
        if (firstActivityMs == null) firstActivityMs = timeMs
        lastActivityMs = timeMs
        triggersSeen.add(triggerLabel)
        if (!appName.isNullOrBlank()) appsSeen.add(appName)
        WatchdogStore.appendLog(this, narrativeLine)
    }

    private fun triggerPhotoCapture(nowMs: Long, allowRetry: Boolean) {
        if (!isArmed) return
        if (!WatchdogNarrator.canTakePhoto(nowMs, lastPhotoMs, cooldownSeconds)) return
        if (!isCapturing.compareAndSet(false, true)) return

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date(nowMs))
        val outFile = File(WatchdogStore.getPhotosDir(this), "foto_$ts.jpg")

        cameraCapture.captureSinglePhoto(
            outFile = outFile,
            onSuccess = { saved ->
                lastPhotoMs = System.currentTimeMillis()
                isCapturing.set(false)
                if (saved.exists() && saved.length() > 0L) {
                    sessionPhotos++
                    WatchdogStore.appendLog(
                        this,
                        WatchdogNarrator.describePhoto(System.currentTimeMillis(), saved.name)
                    )
                    WatchdogStore.notifyPhotoSaved(saved)
                }
            },
            onError = { reason ->
                isCapturing.set(false)
                if (!powerManager.isInteractive) {
                    WatchdogStore.appendLog(this, "[AVISO] Câmera aguardando a tela acender ($reason).")
                } else if (allowRetry && isArmed) {
                    handler.postDelayed({ triggerPhotoCapture(System.currentTimeMillis(), allowRetry = false) }, 1200L)
                } else {
                    WatchdogStore.appendLog(this, "[AVISO] Falha ao capturar foto: $reason")
                }
            }
        )
    }

    private fun stopAndSummarize() {
        handler.removeCallbacksAndMessages(null)
        val wasArmed = isArmed
        isArmed = false

        sensorManager.unregisterListener(this)
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        releaseWakeLock()

        if (wasArmed) {
            val summary = WatchdogNarrator.buildSessionSummary(
                startedAtMs = sessionStartMs,
                endedAtMs = System.currentTimeMillis(),
                totalEvents = sessionEvents,
                totalPhotos = sessionPhotos,
                firstActivityMs = firstActivityMs,
                lastActivityMs = lastActivityMs,
                triggersSeen = triggersSeen.toList(),
                appsSeen = appsSeen.toList()
            )
            WatchdogStore.appendLog(this, summary + "\n")
        }

        WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.STOPPED, 0, activeCameraLabel))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        handler.removeCallbacksAndMessages(null)
        sensorManager.unregisterListener(this)
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        releaseWakeLock()
        cameraCapture.release()
        if (WatchdogStore.snapshot.state != WatchdogState.STOPPED) {
            WatchdogStore.updateState(WatchdogSnapshot(WatchdogState.STOPPED, 0, activeCameraLabel))
        }
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneWatchdog::MonitorLock").apply {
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
