package com.gmichelucci.phonewatchdog

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.UserHandle

/**
 * Recebe eventos oficiais de senha/PIN/padrao incorreto na tela de bloqueio (watch-login).
 * Nao solicita permissoes destrutivas (como apagar dados ou bloquear aparelho).
 */
class WatchdogDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        WatchdogService.onFailedUnlockAttempt(context)
    }
}
