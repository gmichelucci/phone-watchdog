package com.gmichelucci.phonewatchdog

import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent

/**
 * Detecta interacoes reais na tela (toques, rolagem, digitacao e troca de aplicativos)
 * mesmo com o celular parado na mesa e o Phone Watchdog minimizado.
 * So atua quando o monitoramento esta ATIVO e ignora SystemUI (teclado de PIN/bloqueio).
 */
class WatchdogAccessibilityService : AccessibilityService() {

    private var lastPackage = ""
    private var lastScrollMs = 0L
    private var lastTextMs = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (WatchdogStore.snapshot.state != WatchdogState.MONITORING) return

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName || pkg == "com.android.systemui") return

        val appName = resolveAppLabel(pkg)
        val now = System.currentTimeMillis()

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != lastPackage) {
                    lastPackage = pkg
                    WatchdogService.onAccessibilityTrigger("app", appName, "", false)
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = extractReadableLabel(event)
                WatchdogService.onAccessibilityTrigger("click", appName, label, false)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (now - lastScrollMs >= 5000L) {
                    lastScrollMs = now
                    WatchdogService.onAccessibilityTrigger("scroll", appName, "", false)
                }
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (now - lastTextMs >= 3500L) {
                    lastTextMs = now
                    val isPwd = event.isPassword || (event.source?.isPassword == true)
                    val typed = if (isPwd) "" else extractReadableLabel(event)
                    WatchdogService.onAccessibilityTrigger("type", appName, typed, isPwd)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg.substringAfterLast('.')
        } catch (_: Exception) {
            pkg
        }
    }

    private fun extractReadableLabel(event: AccessibilityEvent): String {
        val fromContent = event.contentDescription?.toString()?.trim().orEmpty()
        val fromText = event.text?.joinToString(" ")?.trim().orEmpty()
        val raw = when {
            fromText.isNotEmpty() -> fromText
            fromContent.isNotEmpty() -> fromContent
            else -> ""
        }
        val clean = raw.replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= 70) clean else clean.substring(0, 70) + "..."
    }
}
