package com.calamity.hub

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val p = context.getSharedPreferences("hub", Context.MODE_PRIVATE)
        if (p.getBoolean("always", false)) {
            try {
                context.startForegroundService(Intent(context, TurboService::class.java))
            } catch (e: Throwable) {
            }
        }
        if (p.getBoolean("tyna_always", false) &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                context.startForegroundService(Intent(context, TynaService::class.java))
            } catch (e: Throwable) {
            }
        }
    }
}
