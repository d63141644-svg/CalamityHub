package com.calamity.hub

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import rikka.shizuku.Shizuku
import java.text.Normalizer
import kotlin.concurrent.thread

/** Entende o que você falou e executa: abrir apps, Turbo, limpar RAM e protocolo de otimização. */
class TynaCommands(private val ctx: Context, private val talker: TynaTalker) {
    private val main = Handler(Looper.getMainLooper())

    private val aliases = mapOf(
        "ff" to "free fire",
        "zap" to "whatsapp",
        "zapzap" to "whatsapp",
        "whats" to "whatsapp",
        "face" to "facebook",
        "insta" to "instagram",
        "yt" to "youtube"
    )

    private val verbs = setOf(
        "abrir", "abra", "abre", "iniciar", "inicie", "inicia",
        "executar", "execute", "entrar", "entre"
    )

    private val stop = verbs + setOf(
        "ir", "va", "vai", "no", "na", "em", "o", "a", "os", "as", "do", "da", "de",
        "para", "pra", "app", "aplicativo", "protocolo", "otimizacao", "otimizar",
        "otimiza", "por", "favor", "e", "com", "meu"
    )

    private fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        return n.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun apps(): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinct()
    }

    private fun findApp(phrase: String, hasVerb: Boolean): Pair<String, String>? {
        var p = phrase
        for ((k, v) in aliases) p = p.replace(Regex("\\b$k\\b"), v)
        val ps = p.replace(" ", "")
        if (ps.length < 2) return null
        val wordCount = p.split(" ").size
        var best: Pair<String, String>? = null
        var bestScore = 0
        for (a in apps()) {
            val ls = norm(a.second).replace(" ", "")
            if (ls.length < 2) continue
            val score = when {
                ls == ps -> 1000
                ps.length >= 3 && ls.contains(ps) -> 500 - (ls.length - ps.length)
                ls.length >= 4 && ps.contains(ls) && (hasVerb || wordCount <= 3) -> 300 + ls.length
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                best = a
            }
        }
        return best
    }

    private fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    private fun open(pkg: String): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(i)
            true
        } catch (e: Throwable) {
            false
        }
    }

    private fun setTurbo(on: Boolean) {
        ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putBoolean("always", on).apply()
        val i = Intent(ctx, TurboService::class.java)
        try {
            if (on) ctx.startForegroundService(i) else ctx.stopService(i)
        } catch (e: Throwable) {
        }
    }

    /** Começa uma conversa: a Tyna diz "Pode falar", ouve e executa. */
    fun start() {
        if (!talker.begin()) return
        talker.say("Pode falar.") {
            talker.listenOnce { heard -> handle(heard) { talker.end() } }
        }
    }

    fun handle(heard: String, done: () -> Unit) {
        var t = norm(heard)
        for (w in listOf("ok tyna", "oi tyna", "tyna", "tina", "taina", "tayna", "thaina")) {
            t = t.replace(Regex("\\b$w\\b"), " ")
        }
        t = t.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) {
            talker.say("Não ouvi nenhum comando.") { done() }
            return
        }
        val words = t.split(" ")
        val phrase = words.filter { it !in stop }.joinToString(" ")
        val hasVerb = words.any { it in verbs }

        if (t.contains("cancel") || t.contains("esquece") || t.contains("deixa pra la")) {
            talker.say("Ok.") { done() }
            return
        }

        val wantsApps = t.contains("otimiz") &&
            (words.contains("apps") || words.contains("app") || words.contains("aplicativos"))
        if (wantsApps) {
            if (!shizukuReady()) {
                talker.say("O Shizuku não está rodando.") { done() }
                return
            }
            talker.say("Otimizando os apps. Isso demora alguns minutos.") { done() }
            thread {
                try { Sh.run("cmd package compile -m speed-profile -a") } catch (e: Throwable) {}
                main.post { talker.say("A otimização dos apps terminou.") }
            }
            return
        }

        if (t.contains("protocolo") || t.contains("otimiz")) {
            if (!shizukuReady()) {
                talker.say("O Shizuku não está rodando. Abra o Shizuku e tente de novo.") { done() }
                return
            }
            val app = findApp(phrase, hasVerb)
            setTurbo(true)
            thread {
                try { Sh.run("am kill-all") } catch (e: Throwable) {}
                main.post {
                    if (app != null) {
                        val ok = open(app.first)
                        val msg = if (ok) "Protocolo de otimização feito. Abrindo ${app.second}."
                        else "Otimizei, mas não consegui abrir ${app.second}."
                        talker.say(msg) { done() }
                    } else {
                        talker.say("Protocolo de otimização feito. Turbo ligado e memória limpa.") { done() }
                    }
                }
            }
            return
        }

        if (t.contains("turbo")) {
            val off = t.contains("deslig") || t.contains("desativ") || t.contains("parar") || t.contains("para o")
            setTurbo(!off)
            talker.say(if (off) "Turbo desligado." else "Turbo ligado.") { done() }
            return
        }

        if ((t.contains("limp") || t.contains("liber")) && (words.contains("ram") || t.contains("memoria"))) {
            if (!shizukuReady()) {
                talker.say("O Shizuku não está rodando.") { done() }
                return
            }
            thread {
                try { Sh.run("am kill-all") } catch (e: Throwable) {}
                main.post { talker.say("Memória limpa.") { done() } }
            }
            return
        }

        val app = findApp(phrase, hasVerb)
        if (app != null) {
            val ok = open(app.first)
            talker.say(if (ok) "Abrindo ${app.second}." else "Não consegui abrir ${app.second}.") { done() }
            return
        }

        talker.say("Não entendi. Tente: abrir YouTube, ligar turbo, limpar RAM ou protocolo otimização.") { done() }
    }
}
