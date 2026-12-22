package dev.keepongo.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Executado pelo Android logo após uma atualização do APK (Google Play ou sideload):
 * relinkagem imediata das bibliotecas nativas e retomada segura das sessões interrompidas.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        AgentService.onPackageReplaced(context)
    }
}
