package com.calamity.hub

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import rikka.shizuku.Shizuku
import java.net.URLEncoder
import java.text.Normalizer
import kotlin.concurrent.thread

/** Entende o que você falou e executa: abrir/fechar apps, apagar a tela, YouTube, Turbo, RAM. */
class TynaCommands(private val ctx: Context, private val talker: TynaTalker) {
    private val main = Handler(Looper.getMainLooper())

    private val wakeWords = listOf(
        "ok tyna", "oi tyna", "ei tyna", "hey tyna", "e ai tyna",
        "tyna", "tina", "taina", "tayna", "thaina", "tiana", "ty na", "ti na"
    )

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

    private val closers = setOf(
        "fechar", "fecha", "feche", "encerrar", "encerra", "encerre", "matar", "mata", "mate"
    )

    private val searchVerbs = setOf(
        "coloca", "colocar", "coloque", "toca", "tocar", "toque", "bota", "botar", "bote",
        "pesquisa", "pesquisar", "pesquise", "procura", "procurar", "procure",
        "busca", "buscar", "busque"
    )

    private val playVerbs = setOf(
        "coloca", "colocar", "coloque", "toca", "tocar", "toque", "bota", "botar", "bote"
    )

    private val screenOn = setOf("ligar", "liga", "ligue", "acender", "acende", "acenda")

    private val stop = verbs + closers + setOf(
        "ir", "va", "vai", "no", "na", "em", "o", "a", "os", "as", "do", "da", "de",
        "para", "pra", "app", "aplicativo", "protocolo", "otimizacao", "otimizar",
        "otimiza", "por", "favor", "e", "com", "meu"
    )

    private val leadWords = searchVerbs + verbs + setOf(
        "a", "o", "as", "os", "uma", "um", "musica", "musicas", "video", "clipe",
        "pra", "para", "mim", "por", "favor", "la", "ai", "no", "na", "em", "do", "da",
        "pelo", "youtube", "ver", "assistir", "ouvir", "que", "tem"
    )

    private val trailWords = setOf(
        "por", "favor", "pra", "para", "mim", "ai", "la", "no", "na", "em",
        "pelo", "do", "da", "youtube", "agora", "ok"
    )

    fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        return n.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /** A frase tem "Tyna" (ou como o reconhecedor costuma escrever)? */
    fun hasWake(heard: String): Boolean {
        val t = norm(heard)
        return wakeWords.any { Regex("\\b$it\\b").containsMatchIn(t) }
    }

    private fun stripWake(t0: String): String {
        var t = t0
        for (w in wakeWords) t = t.replace(Regex("\\b$w\\b"), " ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    /** O que sobrou depois de tirar o "Tyna" ("" se ela só foi chamada). */
    fun afterWake(heard: String): String = stripWake(norm(heard))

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

    /** Roda um comando com o Shizuku fora da tela principal e avisa quando termina. */
    private fun shell(cmd: String, then: () -> Unit) {
        thread {
            try { Sh.run(cmd) } catch (e: Throwable) {}
            main.post { then() }
        }
    }

    private fun openDirect(pkg: String): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(i)
            true
        } catch (e: Throwable) {
            false
        }
    }

    /** Abre um app. Pelo Shizuku funciona mesmo com o Hub em segundo plano. */
    private fun launch(pkg: String, done: (Boolean) -> Unit) {
        thread {
            var ok = false
            if (shizukuReady()) {
                try {
                    val r = Sh.run("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
                    ok = r.second.contains("Events injected")
                } catch (e: Throwable) {
                }
            }
            if (!ok) ok = openDirect(pkg)
            main.post { done(ok) }
        }
    }

    private fun forceStop(pkg: String, done: (Boolean) -> Unit) {
        thread {
            val ok = try { Sh.run("am force-stop $pkg").first == 0 } catch (e: Throwable) { false }
            main.post { done(ok) }
        }
    }

    private fun searchYoutube(q: String, done: (Boolean) -> Unit) {
        val url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
        thread {
            var ok = false
            if (shizukuReady()) {
                try {
                    val r = Sh.run("am start -a android.intent.action.VIEW -d '$url' -p com.google.android.youtube")
                    ok = !r.second.contains("error", ignoreCase = true)
                } catch (e: Throwable) {
                }
            }
            if (!ok) {
                ok = try {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.google.android.youtube")
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    true
                } catch (e: Throwable) {
                    false
                }
            }
            main.post { done(ok) }
        }
    }

    /** Tira as palavras de comando do começo e do fim e deixa só o que buscar. */
    private fun youtubeQuery(t: String): String {
        val ws = t.split(" ").filter { it.isNotEmpty() }.toMutableList()
        while (ws.isNotEmpty() && ws.first() in leadWords) ws.removeAt(0)
        while (ws.isNotEmpty() && ws.last() in trailWords) ws.removeAt(ws.size - 1)
        return ws.joinToString(" ")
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
        val t = stripWake(norm(heard))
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

        // ---- tela: apagar / acender ----
        val aboutScreen = t.contains("tela") || words.contains("celular") || words.contains("telefone")
        if (aboutScreen && (t.contains("apag") || t.contains("deslig") || t.contains("bloque"))) {
            if (!shizukuReady()) {
                talker.say("O Shizuku não está rodando.") { done() }
                return
            }
            talker.say("Ok, apagando a tela.") { shell("input keyevent 223") { done() } }
            return
        }
        if (t.contains("tela") && words.any { it in screenOn }) {
            if (!shizukuReady()) {
                talker.say("O Shizuku não está rodando.") { done() }
                return
            }
            shell("input keyevent 224") { talker.say("Tela ligada.") { done() } }
            return
        }

        // ---- otimizar apps (demora) ----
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

        // ---- protocolo de otimização (+ abrir um app) ----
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
                        launch(app.first) { ok ->
                            val msg = if (ok) "Protocolo de otimização feito. Abrindo ${app.second}."
                            else "Otimizei, mas não consegui abrir ${app.second}."
                            talker.say(msg) { done() }
                        }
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
            shell("am kill-all") { talker.say("Memória limpa.") { done() } }
            return
        }

        // ---- fechar apps ----
        if (words.any { it in closers }) {
            if (!shizukuReady()) {
                talker.say("O Shizuku não está rodando.") { done() }
                return
            }
            if (words.any { it == "tudo" || it == "todos" || it == "todas" }) {
                shell("am kill-all") { talker.say("Fechei os apps em segundo plano.") { done() } }
                return
            }
            val app = findApp(phrase, true)
            if (app == null) {
                talker.say("Qual app você quer fechar?") { done() }
                return
            }
            if (app.first == ctx.packageName) {
                talker.say("Eu não consigo me fechar sozinha.") { done() }
                return
            }
            forceStop(app.first) { ok ->
                talker.say(if (ok) "Fechei ${app.second}." else "Não consegui fechar ${app.second}.") { done() }
            }
            return
        }

        // ---- YouTube: buscar / colocar música ----
        val wantsMusic = words.any { it in playVerbs } && t.contains("musica")
        if (t.contains("youtube") || wantsMusic) {
            val q = youtubeQuery(t)
            if (q.isNotEmpty()) {
                searchYoutube(q) { ok ->
                    talker.say(if (ok) "Procurando $q no YouTube." else "Não consegui abrir o YouTube.") { done() }
                }
                return
            }
        }

        // ---- abrir app ----
        val app = findApp(phrase, hasVerb)
        if (app != null) {
            launch(app.first) { ok ->
                talker.say(if (ok) "Abrindo ${app.second}." else "Não consegui abrir ${app.second}.") { done() }
            }
            return
        }

        talker.say("Não entendi. Tente: abrir YouTube, fechar app, apagar a tela, limpar RAM ou colocar uma música no YouTube.") { done() }
    }
}
