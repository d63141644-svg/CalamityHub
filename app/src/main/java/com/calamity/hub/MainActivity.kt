package com.calamity.hub

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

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

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var logCard: LinearLayout
    private lateinit var log: TextView
    private lateinit var gamesBox: LinearLayout
    private lateinit var tynaRow: SwitchRow
    private lateinit var turboRow: SwitchRow
    private lateinit var cleanRow: SwitchRow
    private val toggles = mutableListOf<Pair<String, SwitchRow>>()
    private var talker: TynaTalker? = null
    private var cmds: TynaCommands? = null

    private val permListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }
    private val binderListener = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }
    private val deadListener = Shizuku.OnBinderDeadListener { runOnUiThread { refresh() } }

    private fun prefs() = getSharedPreferences("hub", MODE_PRIVATE)

    private fun games(): Set<String> = prefs().getStringSet("games", emptySet()) ?: emptySet()

    private fun optimizedSet(): Set<String> =
        prefs().getStringSet("opt_games", emptySet()) ?: emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Tema.BG_TOP
        window.navigationBarColor = Tema.BG_BOTTOM

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)

        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(24), dp(20), dp(32))

        // ---- topo ----
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Throwable) {
            ""
        }
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.BOTTOM
        val t1 = label("CALAMITY ", 24f, Tema.TEXT, true)
        t1.letterSpacing = 0.08f
        val t2 = label("HUB", 24f, Tema.RED, true)
        t2.letterSpacing = 0.08f
        head.addView(t1)
        head.addView(t2)
        head.addView(label("  v$version", 12f, Tema.MUTED))
        root.addView(head, params())

        val pill = LinearLayout(this)
        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.background = shape(Tema.CARD, 20, Tema.CARD_STROKE)
        pill.setPadding(dp(14), dp(10), dp(14), dp(10))
        statusDot = View(this)
        statusDot.background = shape(Tema.MUTED, 6)
        val dotLp = LinearLayout.LayoutParams(dp(12), dp(12))
        dotLp.rightMargin = dp(10)
        pill.addView(statusDot, dotLp)
        statusText = label("", 13f, Tema.TEXT)
        pill.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pill.setOnClickListener { onStatusTap() }
        root.addView(pill, params(14))

        // resultado dos comandos (aparece aqui em cima para você ver sem rolar)
        logCard = card()
        logCard.visibility = View.GONE
        log = label("", 13f, Color.parseColor("#C8FFC8"))
        log.typeface = Typeface.MONOSPACE
        log.setTextIsSelectable(true)
        logCard.addView(log)
        root.addView(logCard, params(12))

        // ---- Tyna ----
        val tyna = card()
        tyna.background = shape(Color.parseColor("#4A0E1B"), 18, Color.parseColor("#7A1A2D"))
        tyna.addView(label("Tyna", 22f, Tema.TEXT, true))
        tyna.addView(
            label(
                "Abre apps, liga o Turbo, limpa a RAM e avisa das mensagens do WhatsApp.",
                13f, Color.parseColor("#E8C8CF")
            ),
            params(4)
        )
        tyna.addView(solidButton("🎙  Falar com a Tyna") { talkToTyna() }, params(14))
        tynaRow = switchRow("Sempre ouvindo", "Diga \"Tyna\" mesmo com o Hub fechado") { }
        tynaRow.onToggle = { on -> setTynaAlways(on) }
        tyna.addView(tynaRow.view, params(6))
        tyna.addView(
            ghostButton("⚙  Configurar voz e mensagens") {
                startActivity(Intent(this, TynaActivity::class.java))
            },
            params(8)
        )
        root.addView(tyna, params(18))

        // ---- jogos ----
        root.addView(sectionTitle("Meus jogos"))
        gamesBox = LinearLayout(this)
        gamesBox.orientation = LinearLayout.VERTICAL
        root.addView(gamesBox, params())

        root.addView(sectionTitle("Todos os jogos de uma vez"))
        val all = card()
        all.addView(
            chipRow(
                chip("Performance 70%") {
                    gamesCmd({ p ->
                        "device_config put game_overlay $p mode=2,downscaleFactor=0.7; cmd game mode performance $p; echo 'Performance ligado: $p'"
                    }, "echo 'Feche e abra o jogo de novo'")
                },
                chip("Estável 40 FPS") {
                    gamesCmd({ p ->
                        "device_config put game_overlay $p mode=2,downscaleFactor=1.0,fps=40; cmd game mode performance $p; echo 'Estável 40 FPS ligado: $p'"
                    }, "echo 'Feche e abra o jogo de novo'")
                },
                chip("Normal") {
                    gamesCmd({ p ->
                        "cmd game mode standard $p; device_config delete game_overlay $p; echo 'Normal: $p'"
                    }, "echo 'Feche e abra o jogo de novo'") { clearOptimized() }
                }
            ),
            params()
        )
        all.addView(
            chipRow(
                chip("Compilar jogos") {
                    gamesCmd({ p -> "echo 'Compilando $p...'; cmd package compile -m speed -f $p" }, "echo 'Pronto'")
                },
                chip("Desfazer compilação") {
                    gamesCmd({ p ->
                        "cmd package compile --reset $p; echo 'Padrão restaurado: $p'"
                    }, "echo 'Pronto'") { clearOptimized() }
                }
            ),
            params(6)
        )
        root.addView(all, params())

        // ---- turbo e memória ----
        root.addView(sectionTitle("Turbo e memória"))
        val turbo = card()
        turboRow = switchRow("Turbo sempre ligado", "Fica ativo em segundo plano com o monitor de FPS") { }
        turboRow.onToggle = { on ->
            prefs().edit().putBoolean("always", on).apply()
            val i = Intent(this, TurboService::class.java)
            try {
                if (on) startForegroundService(i) else stopService(i)
            } catch (e: Throwable) {
                showLog("Não consegui mudar o Turbo: $e")
            }
        }
        turbo.addView(turboRow.view)
        turbo.addView(divider())
        cleanRow = switchRow("Limpar RAM ao abrir jogo", "Fecha os apps em segundo plano antes do jogo") { }
        cleanRow.onToggle = { on -> prefs().edit().putBoolean("clean", on).apply() }
        turbo.addView(cleanRow.view)
        root.addView(turbo, params())

        // ---- tela e toque ----
        root.addView(sectionTitle("Tela e toque"))
        val screen = card()
        screen.addView(
            toggleRow(
                "hz90", "Tela fixa em 90Hz", "Em vez do 90Hz automático",
                "settings put system min_refresh_rate 90.0; settings put system peak_refresh_rate 90.0; echo '90Hz fixo ligado'",
                "settings delete system min_refresh_rate; settings delete system peak_refresh_rate; echo 'Voltou ao automático'"
            )
        )
        screen.addView(divider())
        screen.addView(
            toggleRow(
                "fast_touch", "Toque mais rápido", "Reduz o tempo do toque longo",
                "settings put secure long_press_timeout 250; settings put secure multi_press_timeout 250; echo 'Toque rápido ligado'",
                "settings delete secure long_press_timeout; settings delete secure multi_press_timeout; echo 'Toque normal'"
            )
        )
        screen.addView(divider())
        screen.addView(
            toggleRow(
                "fast_anim", "Animações rápidas (0.5x)", "Deixa o sistema mais ágil",
                "settings put global window_animation_scale 0.5; settings put global transition_animation_scale 0.5; settings put global animator_duration_scale 0.5; echo 'Animações 0.5x'",
                "settings put global window_animation_scale 1; settings put global transition_animation_scale 1; settings put global animator_duration_scale 1; echo 'Animações 1x'"
            )
        )
        root.addView(screen, params())

        // ---- manutenção ----
        root.addView(sectionTitle("Manutenção"))
        root.addView(
            ghostButton("Otimizar todos os apps (demora alguns minutos)") {
                exec("cmd package compile -m speed-profile -a")
            },
            params()
        )
        root.addView(
            ghostButton("Auto-início do Shizuku (permissão)") {
                exec("pm grant moe.shizuku.privileged.api android.permission.WRITE_SECURE_SETTINGS && echo 'Permissão concedida'")
            },
            params(8)
        )
        root.addView(
            ghostButton(
                "⚠  REVERTER TUDO (voltar ao padrão)",
                Tema.RED, Tema.RED_DARK
            ) { revertAll() },
            params(18)
        )

        val scroll = ScrollView(this)
        scroll.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Tema.BG_TOP, Tema.BG_BOTTOM)
        )
        scroll.isFillViewport = true
        scroll.addView(root)
        setContentView(scroll)

        Shizuku.addRequestPermissionResultListener(permListener)
        Shizuku.addBinderReceivedListenerSticky(binderListener)
        Shizuku.addBinderDeadListener(deadListener)

        if (prefs().getBoolean("always", false)) {
            try {
                startForegroundService(Intent(this, TurboService::class.java))
            } catch (e: Throwable) {
            }
        }
        syncSwitches()
        rebuildGames()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        syncSwitches()
        rebuildGames()
        // Com o Hub na tela o Android deixa ligar o microfone em segundo plano.
        // Se a Tyna devia estar ouvindo e caiu (reinício do celular, sistema matou), religa aqui.
        if (TynaControl.wanted(this) && TynaControl.hasMic(this) && !TynaControl.running(this)) {
            TynaControl.start(this)
        }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permListener)
        Shizuku.removeBinderReceivedListener(binderListener)
        Shizuku.removeBinderDeadListener(deadListener)
        talker?.shutdown()
        talker = null
        cmds = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (requestCode == 8) {
            if (ok) setTynaAlways(true) else showLog("Sem o microfone a Tyna não consegue ouvir.")
        } else if (requestCode == 7) {
            showLog(if (ok) "Microfone liberado. Toque de novo em 'Falar com a Tyna'." else "Sem o microfone a Tyna não consegue ouvir.")
        }
        syncSwitches()
    }

    // ---------- Tyna ----------

    private fun talkToTyna() {
        if (!TynaControl.hasMic(this)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            showLog("Libere o microfone e toque de novo em 'Falar com a Tyna'.")
            return
        }
        val t = talker ?: TynaTalker(this).also { talker = it }
        val c = cmds ?: TynaCommands(this, t).also { cmds = it }
        showLog("A Tyna está ouvindo...")
        c.start()
    }

    private fun setTynaAlways(on: Boolean) {
        if (!on) {
            TynaControl.stop(this)
            showLog("Tyna parou de ouvir em segundo plano.")
            return
        }
        if (!TynaControl.hasMic(this)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 8)
            tynaRow.view.post { tynaRow.set(false) }
            return
        }
        if (TynaControl.start(this)) {
            showLog(
                "Tyna ouvindo em segundo plano. Diga: \"Tyna, abrir YouTube\".\n" +
                    "Se o celular matar a Tyna, libere a bateria em Configurar voz e mensagens."
            )
        } else {
            showLog("Não consegui iniciar a Tyna.")
            tynaRow.view.post { tynaRow.set(false) }
        }
    }

    // ---------- jogos ----------

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Throwable) {
        pkg
    }

    private fun setOptimized(pkg: String, on: Boolean) {
        val s = optimizedSet().toMutableSet()
        if (on) s.add(pkg) else s.remove(pkg)
        prefs().edit().putStringSet("opt_games", s).apply()
    }

    private fun clearOptimized() {
        prefs().edit().remove("opt_games").apply()
        rebuildGames()
    }

    private fun rebuildGames() {
        gamesBox.removeAllViews()
        val list = games().toList().sortedBy { appLabel(it).lowercase() }
        val opt = optimizedSet()
        if (list.isEmpty()) {
            val c = card()
            c.addView(label("Nenhum jogo escolhido ainda.", 14f, Tema.MUTED))
            gamesBox.addView(c, params())
        }
        for (pkg in list) gamesBox.addView(gameRow(pkg, pkg in opt), params(10))
        gamesBox.addView(ghostButton("＋  Escolher meus jogos") { pickGames() }, params(10))
    }

    private fun gameRow(pkg: String, optimized: Boolean): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = shape(Tema.CARD, 18, Tema.CARD_STROKE)
        row.setPadding(dp(12), dp(12), dp(12), dp(12))

        val icon = ImageView(this)
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        try {
            icon.setImageDrawable(packageManager.getApplicationIcon(pkg))
        } catch (e: Throwable) {
            icon.background = shape(Tema.RED_DARK, 12)
        }
        val iconLp = LinearLayout.LayoutParams(dp(46), dp(46))
        iconLp.rightMargin = dp(12)
        row.addView(icon, iconLp)

        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(label(appLabel(pkg), 15f, Tema.TEXT, true))
        texts.addView(
            label(
                if (optimized) "Otimizado ✔" else "Padrão", 12f,
                if (optimized) Tema.GREEN else Tema.MUTED
            )
        )
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val b = if (optimized) ghostButton("Reverter") { revertGame(pkg) }
        else solidButton("Otimizar") { optimizeGame(pkg) }
        row.addView(
            b,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return row
    }

    private fun optimizeGame(pkg: String) {
        exec(
            "device_config put game_overlay $pkg mode=2,downscaleFactor=0.7; " +
                "cmd game mode performance $pkg; echo 'Performance ligado: $pkg'; " +
                "echo 'Compilando...'; cmd package compile -m speed -f $pkg; " +
                "echo 'Feche e abra o jogo de novo'"
        ) { code ->
            if (code == 0) {
                setOptimized(pkg, true)
                rebuildGames()
            }
        }
    }

    private fun revertGame(pkg: String) {
        exec(
            "cmd game mode standard $pkg; device_config delete game_overlay $pkg; " +
                "cmd package compile --reset $pkg; echo 'Normal: $pkg'; " +
                "echo 'Feche e abra o jogo de novo'"
        ) { code ->
            if (code == 0) {
                setOptimized(pkg, false)
                rebuildGames()
            }
        }
    }

    private fun gamesCmd(each: (String) -> String, tail: String, after: (() -> Unit)? = null) {
        val g = games()
        if (g.isEmpty()) {
            showLog("Escolha seus jogos primeiro (botão \"Escolher meus jogos\").")
            return
        }
        exec(g.joinToString("; ") { each(it) } + "; " + tail) { code ->
            if (code == 0) after?.invoke()
        }
    }

    private fun pickGames() {
        val pm = packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinct()
            .sortedBy { it.second.lowercase() 
