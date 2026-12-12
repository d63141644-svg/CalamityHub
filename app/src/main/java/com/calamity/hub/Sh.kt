package com.calamity.hub

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Roda um comando de shell com privilégio via Shizuku (sem root). */
object Sh {
    fun run(cmd: String): Pair<Int, String> {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        m.isAccessible = true
        // 2>&1: erro e saída no mesmo fluxo, assim nunca trava esperando um dos dois encher
        val p = m.invoke(null, arrayOf("sh", "-c", "( $cmd ) 2>&1"), null, null) as Process
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        return code to out.trim()
    }
}

/** Liga, desliga e confere o serviço da Tyna que fica ouvindo em segundo plano. */
object TynaControl {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    fun wanted(ctx: Context): Boolean = prefs(ctx).getBoolean("tyna_always", false)

    fun hasMic(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun running(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.getRunningServices(100).any { it.service.className == TynaService::class.java.name }
    } catch (e: Throwable) {
        false
    }

    /** Só chame com o Hub aberto na tela: o Android só libera o microfone assim. */
    fun start(ctx: Context): Boolean {
        prefs(ctx).edit().putBoolean("tyna_always", true).apply()
        return try {
            ctx.startForegroundService(Intent(ctx, TynaService::class.java))
            true
        } catch (e: Throwable) {
            prefs(ctx).edit().putBoolean("tyna_always", false).apply()
            false
        }
    }

    fun stop(ctx: Context) {
        prefs(ctx).edit().putBoolean("tyna_always", false).apply()
        ctx.stopService(Intent(ctx, TynaService::class.java))
    }
}

// FIM Sh.kt
