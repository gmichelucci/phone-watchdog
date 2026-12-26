package com.gmichelucci.phonewatchdog

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class WatchdogState {
    STOPPED,
    COUNTDOWN,
    MONITORING
}

data class WatchdogSnapshot(
    val state: WatchdogState = WatchdogState.STOPPED,
    val countdownSec: Int = 0,
    val cameraLabel: String = "Câmera frontal"
)

object WatchdogNarrator {

    private fun hhmmss(timeMs: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timeMs))

    private fun fullDate(timeMs: Long): String =
        SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date(timeMs))

    fun shouldTriggerMotion(magnitude: Float, threshold: Float = 1.4f): Boolean =
        magnitude >= threshold

    fun canTakePhoto(nowMs: Long, lastPhotoMs: Long, cooldownSeconds: Int): Boolean {
        if (lastPhotoMs <= 0L) return true
        return (nowMs - lastPhotoMs) >= cooldownSeconds * 1000L
    }

    fun describeStart(timeMs: Long, cameraLabel: String): String =
        "👁️ [${fullDate(timeMs)}] Monitoramento iniciado ($cameraLabel). Aguardando movimento, tela ou toques em outros apps..."

    fun describeMotion(timeMs: Long, wokeFromIdle: Boolean): String =
        if (wokeFromIdle) {
            "⚠️ [${hhmmss(timeMs)}] Atividade detectada! Alguém pegou ou movimentou o celular."
        } else {
            "• [${hhmmss(timeMs)}] Novo movimento físico detectado no aparelho."
        }

    fun describeScreenOn(timeMs: Long): String =
        "⚠️ [${hhmmss(timeMs)}] A tela do celular foi acesa."

    fun describeUnlocked(timeMs: Long): String =
        "⚠️ [${hhmmss(timeMs)}] O celular foi desbloqueado!"

    fun describeAppOpened(timeMs: Long, appName: String): String =
        "• [${hhmmss(timeMs)}] Abriu ou alternou para \"$appName\"."

    fun describeClick(timeMs: Long, appName: String, detail: String): String =
        if (detail.isNotEmpty()) {
            "• [${hhmmss(timeMs)}] Tocou em \"$detail\" no $appName."
        } else {
            "• [${hhmmss(timeMs)}] Tocou na tela dentro do $appName."
        }

    fun describeScroll(timeMs: Long, appName: String): String =
        "• [${hhmmss(timeMs)}] Rolou a tela para ver mais conteúdo no $appName."

    fun describeTyping(timeMs: Long, appName: String, text: String, isPassword: Boolean): String =
        when {
            isPassword -> "• [${hhmmss(timeMs)}] Digitou em um campo de senha no $appName (conteúdo protegido)."
            text.isNotEmpty() -> "• [${hhmmss(timeMs)}] Digitou \"$text\" no $appName."
            else -> "• [${hhmmss(timeMs)}] Digitou algo no $appName."
        }

    fun describePhoto(timeMs: Long, fileName: String): String =
        "📸 [${hhmmss(timeMs)}] Foto capturada pela câmera ($fileName)."

    fun buildSessionSummary(
        startedAtMs: Long,
        endedAtMs: Long,
        totalEvents: Int,
        totalPhotos: Int,
        firstActivityMs: Long?,
        lastActivityMs: Long?,
        triggersSeen: List<String>,
        appsSeen: List<String> = emptyList()
    ): String {
        val startFmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(startedAtMs))
        val endFmt = hhmmss(endedAtMs)
        val sb = StringBuilder()
        sb.appendLine("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
        sb.appendLine("🧠 Resumo do monitoramento ($startFmt até $endFmt):")
        if (totalEvents == 0) {
            sb.appendLine("   Nenhuma movimentação, toque ou desbloqueio foi detectado nesse período.")
        } else {
            val firstStr = hhmmss(firstActivityMs ?: startedAtMs)
            val lastStr = hhmmss(lastActivityMs ?: endedAtMs)
            sb.appendLine("   Foram detectados $totalEvents evento(s) e $totalPhotos foto(s) capturada(s) entre $firstStr e $lastStr.")
            if (triggersSeen.isNotEmpty()) {
                sb.appendLine("   • Gatilhos registrados: ${triggersSeen.joinToString(", ")}.")
            }
            if (appsSeen.isNotEmpty()) {
                sb.appendLine("   • Apps acessados: ${appsSeen.joinToString(", ")}.")
            }
        }
        sb.append("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
        return sb.toString()
    }
}

object WatchdogStore {

    interface Listener {
        fun onStateChanged(snapshot: WatchdogSnapshot)
        fun onLogAppended(line: String)
        fun onPhotoAdded(file: File)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val fileLock = Any()

    @Volatile
    var snapshot: WatchdogSnapshot = WatchdogSnapshot()
        private set

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
        mainHandler.post { listener.onStateChanged(snapshot) }
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun updateState(newSnapshot: WatchdogSnapshot) {
        snapshot = newSnapshot
        mainHandler.post {
            listeners.forEach { it.onStateChanged(newSnapshot) }
        }
    }

    fun getLogFile(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "eventos.log")
    }

    fun getPhotosDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
        return File(base, "fotos").apply { mkdirs() }
    }

    fun appendLog(context: Context, text: String) {
        synchronized(fileLock) {
            getLogFile(context).appendText(text + "\n", Charsets.UTF_8)
        }
        mainHandler.post {
            listeners.forEach { it.onLogAppended(text) }
        }
    }

    fun readLog(context: Context): String {
        synchronized(fileLock) {
            val file = getLogFile(context)
            return if (file.exists()) file.readText(Charsets.UTF_8).trimEnd() else ""
        }
    }

    fun clearLog(context: Context) {
        synchronized(fileLock) {
            getLogFile(context).writeText("", Charsets.UTF_8)
        }
    }

    fun listPhotos(context: Context): List<File> {
        val dir = getPhotosDir(context)
        return (dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
            ?: emptyArray())
            .sortedByDescending { it.lastModified() }
            .take(100)
    }

    fun clearPhotos(context: Context): Int {
        var failed = 0
        val dir = getPhotosDir(context)
        dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }?.forEach { f ->
            if (!f.delete()) failed++
        }
        return failed
    }

    fun notifyPhotoSaved(file: File) {
        mainHandler.post {
            listeners.forEach { it.onPhotoAdded(file) }
        }
    }
}
