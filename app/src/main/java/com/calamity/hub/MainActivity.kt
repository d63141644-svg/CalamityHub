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

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var logCard: LinearLayout
    private lateinit var log: TextView
    private lateinit var games: GamesPanel
    private lateinit var tynaRow: SwitchRow
    private lateinit var turboRow: SwitchRow
    private lateinit var cleanRow: SwitchRow
    private lateinit var reflexRow: SwitchRow
    private lateinit var absurdRow: SwitchRow
    private val toggles = mutableListOf<Pair<String, SwitchRow>>()
    private var talker: TynaTalker? = null
    private var cmds: TynaCommands? = null

    private val permListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }
    private val binderListener = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }
    private val deadListener = Shizuku.OnBinderDeadListener { runOnUiThread { refresh() } }

    private fun prefs() = getSharedPreferences("hub", MODE_PRIVATE)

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

        // ---- YouTube flutuante ----
        root.addView(sectionTitle("YouTube flutuante"))
        val yt = card()
        yt.addView(label("Abre o YouTube numa janelinha por cima do jogo. Arraste pela barra e puxe o canto para redimensionar.", 13f, Tema.MUTED))
        yt.addView(solidButton("▶  Abrir YouTube flutuante") { YoutubeControl.start(this) }, params(12))
        yt.addView(ghostButton("✕  Fechar janela") { YoutubeControl.stop(this) }, params(8))
        root.addView(yt, params())

        // ---- jogos ----
        games = GamesPanel(this)
        root.addView(sectionTitle("Meus jogos"))
        root.addView(games.view, params())
        root.addView(sectionTitle("Todos os jogos de uma vez"))
        root.addView(games.allGamesCard(), params())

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

        // ---- modo absurdo ----
        root.addView(sectionTitle("Velocidade máxima"))
        val absurd = card()
        absurd.addView(
            label(
                "Tudo de uma vez: Modo Reflexo, seus jogos pedindo até 90 FPS na resolução normal " +
                    "e mais apps mantidos na memória para abrirem mais rápido.",
                13f, Tema.MUTED
            )
        )
        absurdRow = switchRow("Modo Absurdo", "Jogos até 90 FPS e apps abrindo mais rápido") { }
        absurdRow.onToggle = { on -> setAbsurd(on) }
        absurd.addView(absurdRow.view, params(8))
        root.addView(absurd, params())

        // ---- modo reflexo ----
        root.addView(sectionTitle("Toque ultra responsivo"))
        val reflex = card()
        reflex.addView(
            label(
                "Liga tudo de uma vez para o celular responder na hora: tela fixa em 90Hz, " +
                    "animações desligadas, toque longo mais curto e sem efeito de desfoque.",
                13f, Tema.MUTED
            )
        )
        reflexRow = switchRow("Modo Reflexo", "Um toque e o sistema fica o mais ágil possível") { }
        reflexRow.onToggle = { on -> setReflex(on) }
        reflex.addView(reflexRow.view, params(8))
        reflex.addView(divider())
        reflex.addView(ghostButton("🔍  Ver ajustes de toque do meu celular") { probeTouch() }, params(10))
        root.addView(reflex, params())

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
        games.rebuild()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        syncSwitches()
        games.rebuild()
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

    // ---------- peças da tela ----------

    /** Interruptor que liga/desliga uma configuração do sistema via Shizuku. */
    private fun toggleRow(key: String, title: String, sub: String, onCmd: String, offCmd: String): View {
        val row = switchRow(title, sub) { }
        row.onToggle = { on ->
            if (!shizukuReady()) {
                showLog("Shizuku não está pronto. Veja o status no topo.")
                row.view.post { row.set(!on) }
            } else {
                prefs().edit().putBoolean(key, on).apply()
                exec(if (on) onCmd else offCmd)
            }
        }
        row.set(prefs().getBoolean(key, false))
        toggles.add(key to row)
        return row.view
    }

    private fun syncSwitches() {
        tynaRow.set(TynaControl.wanted(this))
        turboRow.set(prefs().getBoolean("always", false))
        cleanRow.set(prefs().getBoolean("clean", true))
        reflexRow.set(prefs().getBoolean("reflex", false))
        absurdRow.set(prefs().getBoolean("absurd", false))
        for ((k, r) in toggles) r.set(prefs().getBoolean(k, false))
    }

    fun showLog(msg: String) {
        log.text = msg
        logCard.visibility = View.VISIBLE
    }

    // ---------- Modo Reflexo ----------

    private val reflexOn =
        "settings put secure long_press_timeout 200; settings put secure multi_press_timeout 200; " +
            "settings put global window_animation_scale 0; settings put global transition_animation_scale 0; " +
            "settings put global animator_duration_scale 0; " +
            "settings put system min_refresh_rate 90.0; settings put system peak_refresh_rate 90.0; " +
            "settings put global disable_window_blurs 1; " +
            "echo 'Modo Reflexo ligado: 90Hz fixo, animações desligadas, toque longo 200 ms, sem desfoque.'"

    private val reflexOff =
        "settings delete secure long_press_timeout; settings delete secure multi_press_timeout; " +
            "settings put global window_animation_scale 1; settings put global transition_animation_scale 1; " +
            "settings put global animator_duration_scale 1; " +
            "settings delete system min_refresh_rate; settings delete system peak_refresh_rate; " +
            "settings delete global disable_window_blurs; " +
            "echo 'Modo Reflexo desligado. Tudo voltou ao padrão.'"

    private fun setReflex(on: Boolean) {
        if (!shizukuReady()) {
            showLog("Shizuku não está pronto. Veja o status no topo.")
            reflexRow.view.post { reflexRow.set(!on) }
            return
        }
        prefs().edit()
            .putBoolean("reflex", on)
            .putBoolean("hz90", on)
            .putBoolean("fast_touch", on)
            .putBoolean("fast_anim", on)
            .apply()
        syncSwitches()
        exec(if (on) reflexOn else reflexOff)
    }

    /** Lista os ajustes de toque que existem de verdade neste celular (cada marca tem os seus). */
    private fun probeTouch() {
        exec(
            "for ns in system secure global; do " +
                "settings list \$ns | grep -i -E 'touch|sensib|glove|palm|panel|stylus|tp_' | sed \"s/^/\$ns: /\"; " +
                "done | head -60; " +
                "echo '--- fim --- (se nada apareceu acima, este celular não tem ajuste de sensibilidade acessível por aqui)'"
        )
    }

    // ---------- Modo Absurdo ----------

    private val cacheOn =
        "device_config put activity_manager max_cached_processes 64; " +
            "device_config put activity_manager max_phantom_processes 2147483647; " +
            "settings put global settings_enable_monitor_phantom_procs false"

    private val cacheOff =
        "device_config delete activity_manager max_cached_processes; " +
            "device_config delete activity_manager max_phantom_processes; " +
            "settings delete global settings_enable_monitor_phantom_procs"

    private fun setAbsurd(on: Boolean) {
        if (!shizukuReady()) {
            showLog("Shizuku não está pronto. Veja o status no topo.")
            absurdRow.view.post { absurdRow.set(!on) }
            return
        }
        val g = games.selected().toSet()
        val perGame = g.joinToString("; ") { p ->
            if (on) {
                "device_config put game_overlay $p mode=2,downscaleFactor=1.0,fps=90; cmd game mode performance $p"
            } else {
                "cmd game mode standard $p; device_config delete game_overlay $p"
            }
        }
        val msg = if (on) {
            if (g.isEmpty()) "Modo Absurdo ligado (sistema e apps). Escolha seus jogos em Meus jogos para liberar o 90 FPS neles."
            else "Modo Absurdo ligado em ${g.size} jogo(s). Feche e abra os jogos de novo."
        } else {
            "Modo Absurdo desligado. Tudo voltou ao padrão."
        }
        val cmd = (if (on) reflexOn else reflexOff) + "; " +
            (if (on) cacheOn else cacheOff) +
            (if (perGame.isNotEmpty()) "; $perGame" else "") +
            "; echo '$msg'"
        val e = prefs().edit()
            .putBoolean("absurd", on)
            .putBoolean("reflex", on)
            .putBoolean("hz90", on)
            .putBoolean("fast_touch", on)
            .putBoolean("fast_anim", on)
        if (on) e.putStringSet("opt_games", g) else e.remove("opt_games")
        e.apply()
        syncSwitches()
        games.rebuild()
        exec(cmd)
    }

    // ---------- Shizuku ----------

    private fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    private fun onStatusTap() {
        val running = try { Shizuku.pingBinder() } catch (e: Throwable) { false }
        if (!running) {
            showLog("Abra o app Shizuku e toque em Iniciar.")
            return
        }
        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (e: Throwable) {
                     false
        }
        if (!granted) Shizuku.requestPermission(100) else refresh()
    }

    private fun refresh() {
        val running = try { Shizuku.pingBinder() } catch (e: Throwable) { false }
        val granted = running && shizukuReady()
        when {
            !running -> {
                statusDot.background = shape(Tema.RED, 6)
                statusText.text = "Shizuku não está rodando. Abra o Shizuku e toque em Iniciar."
            }
            !granted -> {
                statusDot.background = shape(Tema.AMBER, 6)
                statusText.text = "Shizuku rodando. Toque aqui para dar permissão."
            }
            else -> {
                statusDot.background = shape(Tema.GREEN, 6)
                statusText.text = "Shizuku rodando e autorizado"
            }
        }
    }

    fun exec(cmd: String, after: ((Int) -> Unit)? = null) {
        if (!shizukuReady()) {
            showLog("Shizuku não está pronto. Veja o status no topo.")
            return
        }
        showLog("Executando... (pode demorar, não saia do Hub)")
        thread {
            val r = try { Sh.run(cmd) } catch (e: Throwable) { -1 to "Erro: $e" }
            runOnUiThread {
                showLog("código ${r.first}\n${r.second}")
                Toast.makeText(
                    this,
                    if (r.first == 0) "Pronto" else "Terminou com erro (código ${r.first})",
                    Toast.LENGTH_SHORT
                ).show()
                after?.invoke(r.first)
            }
        }
    }

    private fun revertAll() {
        prefs().edit()
            .putBoolean("always", false)
            .putBoolean("reflex", false)
            .putBoolean("absurd", false)
            .putBoolean("fast_touch", false)
            .putBoolean("fast_anim", false)
            .remove("opt_games")
            .apply()
        stopService(Intent(this, TurboService::class.java))
        syncSwitches()
        games.rebuild()
        val mine = games.selected().joinToString("; ") { p ->
            "cmd game mode standard $p; device_config delete game_overlay $p"
        }
        val parts = mutableListOf(
            "for p in \$(device_config list game_overlay | cut -d= -f1); do cmd game mode standard \$p; device_config delete game_overlay \$p; done"
        )
        if (mine.isNotEmpty()) parts.add(mine)
        parts.add("settings delete secure long_press_timeout")
        parts.add("settings delete secure multi_press_timeout")
        parts.add("settings put global window_animation_scale 1")
        parts.add("settings put global transition_animation_scale 1")
        parts.add("settings put global animator_duration_scale 1")
        parts.add("settings delete global disable_window_blurs")
        parts.add(cacheOff)
        parts.add("echo 'Revertido ao padrão (90Hz e tamanho da tela não foram alterados).'")
        exec(parts.joinToString("; "))
    }
}

// FIM MainActivity.kt
