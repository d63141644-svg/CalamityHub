package com.calamity.hub

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread
import kotlin.math.abs

/** Liga/desliga o Game Hub flutuante. */
object HubControl {
    const val ACTION_STOP = "com.calamity.hub.HUB_STOP"

    fun start(ctx: Context): Boolean {
        if (!Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${ctx.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Throwable) {
            }
            return false
        }
        return try {
            ctx.startForegroundService(Intent(ctx, HubService::class.java))
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun stop(ctx: Context) {
        try {
            ctx.stopService(Intent(ctx, HubService::class.java))
        } catch (e: Throwable) {
        }
    }
}

class HubService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager

    private var hud: FrameLayout? = null
    private var lp: WindowManager.LayoutParams? = null
    private var pill: LinearLayout? = null
    private var pillFps: TextView? = null
    private var panel: LinearLayout? = null
    private var bodyBox: FrameLayout? = null
    private var toolsView: View? = null
    private var winsView: View? = null
    private var pageBtn: TextView? = null
    private var fpsV: TextView? = null
    private var ramV: TextView? = null
    private var cpuV: TextView? = null
    private var tmpV: TextView? = null
    private var expanded = false
    private var page = 0

    private val wins = mutableListOf<FloatWin>()
    private val winHex = mutableMapOf<String, HexView>()
    private var timerHex: HexView? = null
    private var recHex: HexView? = null

    @Volatile private var busy = false
    private var granted = false
    private var lastQuery = 0L
    private var current = ""
    private var goodLayer = ""
    private var goodPkg = ""
    private var lastTotal = 0L
    private var lastIdle = 0L
    private var lastHeat = 0L
    private var timerEnd = 0L
    private var timerMin = 0
    private var recording = false
    private val ignore = setOf("com.android.systemui", "android")

    private val loop = object : Runnable {
        override fun run() {
            try { tick() } catch (e: Throwable) {}
            h.postDelayed(this, if (expanded) 1500L else 2500L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel("hubfloat", "Game Hub flutuante", NotificationManager.IMPORTANCE_LOW)
            )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == HubControl.ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(32, notif())
        if (hud == null) build()
        h.removeCallbacks(loop)
        h.post(loop)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun notif(): Notification {
        val stop = PendingIntent.getService(
            this, 9,
            Intent(this, HubService::class.java).setAction(HubControl.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, "hubfloat")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Calamity Game Hub")
            .setContentText("Painel flutuante ligado")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Desligar", stop)
            .build()
    }

    // ---------------------------------------------------------------- utilidades

    private fun prefs() = getSharedPreferences("hub", MODE_PRIVATE)

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun ready(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    private fun sh(cmd: String, after: ((Pair<Int, String>) -> Unit)? = null) {
        thread {
            val r = try { Sh.run(cmd) } catch (e: Throwable) { -1 to "Erro: $e" }
            if (after != null) h.post { after(r) }
        }
    }

    private fun screen(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val d = resources.displayMetrics
            d.widthPixels to d.heightPixels
        }
    }

    private fun applyHud() {
        try {
            val r = hud ?: return
            wm.updateViewLayout(r, lp)
        } catch (e: Throwable) {
        }
    }

    private fun attachDrag(v: View, onTap: (() -> Unit)?) {
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        v.setOnTouchListener { _, ev ->
            val l = lp
            if (l != null) {
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = ev.rawX; sy = ev.rawY; ox = l.x; oy = l.y; moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (ev.rawX - sx).toInt()
                        val dy = (ev.rawY - sy).toInt()
                        if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                        if (moved) {
                            l.x = ox + dx
                            l.y = oy + dy
                            applyHud()
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) onTap?.invoke()
                }
            }
            true
        }
    }

    // ---------------------------------------------------------------- montagem da tela

    private fun grid(items: List<View>, cols: Int): LinearLayout {
        val g = LinearLayout(this)
        g.orientation = LinearLayout.VERTICAL
        g.gravity = Gravity.CENTER_HORIZONTAL
        for (rowItems in items.chunked(cols)) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_HORIZONTAL
            for (it in rowItems) r.addView(it)
            g.addView(r)
        }
        return g
    }

    private fun build() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        wm = getSystemService(WindowManager::class.java)
        val (sw, scrH) = screen()
        val panelW = (sw - dp(16)).coerceAtMost(dp(560))
        val cols = ((panelW - dp(28)) / dp(62)).coerceIn(3, 8)
        val bodyMax = (scrH * 0.55f).toInt()

        val frame = FrameLayout(this)

        // ---- bolinha compacta (cantinho) ----
        val p = LinearLayout(this)
        p.orientation = LinearLayout.HORIZONTAL
        p.gravity = Gravity.CENTER_VERTICAL
        p.background = shape(Color.parseColor("#E61B0A10"), 16, Color.parseColor("#7A1A2D"))
        p.setPadding(dp(12), dp(6), dp(12), dp(6))
        p.addView(label("◆", 11f, Tema.RED, true))
        val pf = label("FPS --", 14f, Tema.GREEN, true)
        pf.setPadding(dp(6), 0, 0, 0)
        p.addView(pf)
        attachDrag(p) { setExpanded(true) }
        frame.addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- painel aberto ----
        val pn = LinearLayout(this)
        pn.orientation = LinearLayout.VERTICAL
        pn.background = shape(Color.parseColor("#F2150810"), 18, Color.parseColor("#7A1A2D"))
        pn.setPadding(dp(12), dp(10), dp(12), dp(12))
        pn.visibility = View.GONE

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = label("CALAMITY HUB", 13f, Tema.RED, true)
        title.letterSpacing = 0.12f
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = label("—", 20f, Tema.TEXT, true)
        close.setPadding(dp(16), 0, dp(4), 0)
        close.setOnClickListener { setExpanded(false) }
        header.addView(close)
        attachDrag(title, null)
        pn.addView(header)

        val stats = LinearLayout(this)
        stats.orientation = LinearLayout.HORIZONTAL
        stats.gravity = Gravity.CENTER
        fun stat(name: String): TextView {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = Gravity.CENTER_HORIZONTAL
            val v = label("--", 20f, Tema.TEXT, true)
            col.addView(v)
            col.addView(label(name, 10f, Tema.MUTED))
            stats.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return v
        }
        fpsV = stat("FPS")
        ramV = stat("RAM")
        cpuV = stat("CPU")
        tmpV = stat("TEMP")
        pn.addView(stats, params(8))

        val box = FrameLayout(this)
        pn.addView(box, params(8))

        // ---- página 1: ferramentas ----
        val toolsCol = LinearLayout(this)
        toolsCol.orientation = LinearLayout.VERTICAL
        toolsCol.addView(grid(buildTools(), cols))
        toolsCol.addView(buildSliders(), params(8))
        val toolsScroll = MaxHScroll(this, bodyMax)
        toolsScroll.addView(toolsCol)
        toolsView = toolsScroll

        // ---- página 2: janelas flutuantes ----
        val winsCol = LinearLayout(this)
        winsCol.orientation = LinearLayout.VERTICAL
        winsCol.addView(grid(buildWinHexes(), cols))
        winsCol.addView(
            label("Toque para abrir. Toque de novo para fechar. Máx. 3 janelas.", 11f, Tema.MUTED),
            params(6)
        )
        val winsScroll = MaxHScroll(this, bodyMax)
        winsScroll.addView(winsCol)
        winsView = winsScroll

        // ---- botão do meio ----
        val pb = TextView(this)
        pb.textSize = 14f
        pb.setTextColor(Color.WHITE)
        pb.typeface = android.graphics.Typeface.DEFAULT_BOLD
        pb.gravity = Gravity.CENTER
        pb.background = shape(Tema.RED_DARK, 14)
        pb.setPadding(dp(16), dp(10), dp(16), dp(10))
        pb.setOnClickListener { showPage(1 - page) }
        pn.addView(pb, params(10))

        frame.addView(pn, FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT))

        val l = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        l.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        l.x = 0
        l.y = dp(6)

        hud = frame
        lp = l
        pill = p
        pillFps = pf
        panel = pn
        bodyBox = box
        pageBtn = pb
        wm.addView(frame, l)
        showPage(0)
    }

    private fun setExpanded(on: Boolean) {
        expanded = on
        pill?.visibility = if (on) View.GONE else View.VISIBLE
        panel?.visibility = if (on) View.VISIBLE else View.GONE
        applyHud()
        if (on) tick()
    }

    private fun showPage(p: Int) {
        page = p
        val box = bodyBox ?: return
        box.removeAllViews()
        val v = (if (p == 0) toolsView else winsView) ?: return
        box.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pageBtn?.text = if (p == 0) "▦  Janelas flutuantes" else "◀  Ferramentas"
        applyHud()
    }

    // ---------------------------------------------------------------- ferramentas

    private fun buildTools(): List<View> {
        val out = mutableListOf<View>()

        // Taxa de Hz: AUTO -> 90 -> 60 -> AUTO
        val hz = HexView(this, "⏱", "Taxa de Hz")
        val hzCmds = listOf(
            "settings delete system min_refresh_rate; settings delete system peak_refresh_rate",
            "settings put system min_refresh_rate 90.0; settings put system peak_refresh_rate 90.0",
            "settings put system min_refresh_rate 60.0; settings put system peak_refresh_rate 60.0"
        )
        val hzBadge = listOf("AUTO", "90", "60")
        fun hzShow(step: Int) {
            hz.badge = hzBadge[step]
            hz.active = step != 0
        }
        hzShow(prefs().getInt("hud_hz", 0).coerceIn(0, 2))
        hz.setOnClickListener {
            if (!ready()) { toast("Shizuku não está pronto."); return@setOnClickListener }
            val step = (prefs().getInt("hud_hz", 0) + 1) % 3
            prefs().edit().putInt("hud_hz", step).apply()
            hzShow(step)
            sh(hzCmds[step])
            toast("Taxa de Hz: ${hzBadge[step]}")
        }
        out.add(hz)

        // Turbo (mesmo serviço do Hub)
        val tb = HexView(this, "⚡", "Turbo")
        tb.active = prefs().getBoolean("always", false)
        tb.setOnClickListener {
            val on = !tb.active
            tb.active = on
            prefs().edit().putBoolean("always", on).apply()
            try {
                val i = Intent(this, TurboService::class.java)
                if (on) startForegroundService(i) else stopService(i)
            } catch (e: Throwable) {
                toast("Não consegui mudar o Turbo.")
            }
            toast(if (on) "Turbo ligado" else "Turbo desligado")
        }
        out.add(tb)

        // Limpar RAM
        val ram = HexView(this, "🧹", "Limpar RAM")
        ram.setOnClickListener {
            if (!ready()) { toast("Shizuku não está pronto."); return@setOnClickListener }
            ram.active = true
            sh("am kill-all") {
                ram.active = false
                toast("Memória limpa")
            }
        }
        out.add(ram)

        out.add(shToggle("dnd", "🔕", "Não perturbe",
            "cmd notification set_dnd priority || settings put global zen_mode 1",
            "cmd notification set_dnd off || settings put global zen_mode 0",
            "Não perturbe ligado", "Não perturbe desligado"))
        out.add(shToggle("heads", "🚫", "Bloq. notif.",
            "settings put global heads_up_notifications_enabled 0",
            "settings put global heads_up_notifications_enabled 1",
            "Avisos na tela bloqueados", "Avisos na tela liberados"))
        out.add(shToggle("saver", "🔋", "Economia",
            "settings put global low_power 1",
            "settings put global low_power 0",
            "Economia de bateria ligada", "Economia de bateria desligada"))
        out.add(shToggle("touches", "👆", "Ver toques",
            "settings put system show_touches 1",
            "settings put system show_touches 0",
            "Mostrando os toques", "Toques escondidos"))

        // Captura de tela
        val cap = HexView(this, "📸", "Captura")
        cap.setOnClickListener {
            if (!ready()) { toast("Shizuku não está pronto."); return@setOnClickListener }
            cap.active = true
            sh("mkdir -p /sdcard/Pictures/CalamityHub; screencap -p /sdcard/Pictures/CalamityHub/captura_\$(date +%H%M%S).png && echo OK") { r ->
                cap.active = false
                toast(if (r.second.contains("OK")) "Captura salva em Imagens/CalamityHub" else "Não consegui capturar")
            }
        }
        out.add(cap)

        // Gravar tela (sem áudio, até 3 min por vez)
        val rec = HexView(this, "⏺", "Gravar")
        rec.setOnClickListener {
            if (!ready()) { toast("Shizuku não está pronto."); return@setOnClickListener }
            if (!recording) {
                recording = true
                rec.active = true
                toast("Gravando (até 3 min, sem som)")
                thread {
                    try {
                        Sh.run("mkdir -p /sdcard/Movies/CalamityHub; screenrecord --time-limit 180 /sdcard/Movies/CalamityHub/gravacao_\$(date +%H%M%S).mp4")
                    } catch (e: Throwable) {
                    }
                    h.post {
                        recording = false
                        rec.active = false
                        toast("Gravação salva em Filmes/CalamityHub")
                    }
                }
            } else {
                sh("pkill -2 screenrecord")
            }
        }
        recHex = rec
        out.add(rec)

        // Desligar tela (o jogo segue aberto; liga de novo no botão de energia)
        val off = HexView(this, "⏻", "Desligar tela")
        off.setOnClickListener {
            if (!ready()) { toast("Shizuku não está pronto."); return@setOnClickListener }
            sh("input keyevent 223")
        }
        out.add(off)

        // Timer: desligado -> 15 -> 30 -> 60
        val tm = HexView(this, "⏳", "Timer")
        tm.setOnClickListener {
            val opts = intArrayOf(0, 15, 30, 60)
            timerMin = opts[(opts.indexOf(timerMin) + 1) % opts.size]
            timerEnd = if (timerMin > 0) System.currentTimeMillis() + timerMin * 60_000L else 0L
            tm.active = timerMin > 0
            tm.badge = if (timerMin > 0) "${timerMin}m" else null
            toast(if (timerMin > 0) "Timer: $timerMin min" else "Timer desligado")
        }
        timerHex = tm
        out.add(tm)

        // Alerta de calor
        val heat = HexView(this, "🌡", "Alerta calor")
        heat.active = prefs().getBoolean("hud_heat", true)
        heat.setOnClickListener {
            val on = !heat.active
            heat.active = on
            prefs().edit().putBoolean("hud_heat", on).apply()
            toast(if (on) "Aviso de calor ligado (42°C)" else "Aviso de calor desligado")
        }
        out.add(heat)

        // Voltar ao app do Hub
        val app = HexView(this, "↩", "Ir ao Hub")
        app.setOnClickListener {
            try {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Throwable) {
                toast("Não consegui abrir o Hub.")
            }
        }
        out.add(app)

        // Desligar o Game Hub flutuante
        val quit = HexView(this, "✕", "Sair")
        quit.setOnClickListener { stopSelf() }
        out.add(quit)

        return out
    }

    private fun shToggle(
        id: String, icon: String, label: String,
        onCmd: String, offCmd: String, msgOn: String, msgOff: String
    ): HexView {
        val v = HexView(this, icon, label)
        v.active = prefs().getBoolean("hud_$id", false)
        v.setOnClickListener {
            if (!ready()) { toast("Shizuku não está pronto."); return@setOnClickListener }
            val on = !v.active
            v.active = on
            prefs().edit().putBoolean("hud_$id", on).apply()
            sh(if (on) onCmd else offCmd)
            toast(if (on) msgOn else msgOff)
        }
        return v
    }

    private fun buildSliders(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        fun row(icon: String, bar: SeekBar): LinearLayout {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            val ic = label(icon, 16f, Tema.TEXT)
            ic.setPadding(dp(4), 0, dp(8), 0)
            r.addView(ic)
            r.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return r
        }

        // brilho
        val br = SeekBar(this)
        br.max = 255
        br.progress = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Throwable) {
            128
        }
        var lastSet = 0L
        br.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && System.currentTimeMillis() - lastSet > 150L) {
                    lastSet = System.currentTimeMillis()
                    setBrightness(p)
                }
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}

            override fun onStopTrackingTouch(s: SeekBar?) {
                setBrightness(s?.progress ?: 128)
            }
        })
        col.addView(row("☀", br))

        // volume
        val am = getSystemService(AudioManager::class.java)
        val vol = SeekBar(this)
        vol.max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        vol.progress = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        vol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    try { am.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0) } catch (e: Throwable) {}
                }
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(row("🔊", vol), params(4))
        return col
    }

    private fun setBrightness(p: Int) {
        if (!ready()) return
        val v = p.coerceIn(1, 255)
        sh("settings put system screen_brightness_mode 0; settings put system screen_brightness $v")
    }

    // ---------------------------------------------------------------- janelas flutuantes

    private fun buildWinHexes(): List<View> {
        val out = mutableListOf<View>()
        for (spec in Apps.list) {
            val v = HexView(this, spec.icon, spec.name)
            v.setOnClickListener { toggleWin(spec, v) }
            winHex[spec.id] = v
            out.add(v)
        }
        val all = HexView(this, "✕", "Fechar todas")
        all.setOnClickListener { closeAllWins() }
        out.add(all)
        return out
    }

    private fun toggleWin(spec: AppSpec, v: HexView) {
        val ex = wins.firstOrNull { it.spec.id == spec.id }
        if (ex != null) {
            ex.close()
            return
        }
        if (wins.size >= 3) {
            toast("Máximo de 3 janelas abertas (o celular fica pesado).")
            return
        }
        val w = FloatWin(this, wm, spec, wins.size) { closed ->
            wins.remove(closed)
            winHex[closed.spec.id]?.active = false
        }
        wins.add(w)
        w.show()
        v.active = true
        setExpanded(false)
    }

    private fun closeAllWins() {
        for (w in wins.toList()) w.close()
    }

    // ---------------------------------------------------------------- estatísticas

    private fun batteryTemp(): Float {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
    }

    private fun tick() {
        // parte leve, na tela principal
        val am = getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val ramPct = if (mi.totalMem > 0) (100 * (mi.totalMem - mi.availMem) / mi.totalMem).toInt() else 0
        val temp = batteryTemp()
        ramV?.text = "$ramPct%"
        tmpV?.text = "%.0f°".format(temp)

        val now = System.currentTimeMillis()
        if (timerEnd > 0L) {
            if (now >= timerEnd) {
                timerEnd = 0L
                timerMin = 0
                timerHex?.active = false
                timerHex?.badge = null
                toast("⏰ O tempo do timer acabou!")
            } else {
                timerHex?.badge = "${(timerEnd - now + 59_999L) / 60_000L}m"
            }
        }
        if (prefs().getBoolean("hud_heat", true) && temp >= 42f && now - lastHeat > 120_000L) {
            lastHeat = now
            toast("🔥 Celular quente: ${"%.0f".format(temp)}°C. Faça uma pausa.")
        }

        // parte pesada (Shizuku), fora da tela principal
        if (busy || !ready()) return
        busy = true
        thread {
            var fps = -1
            var cpu = -1
            try {
                if (!granted) {
                    Sh.run("appops set $packageName GET_USAGE_STATS allow; appops set $packageName SYSTEM_ALERT_WINDOW allow")
                    granted = true
                }
                val pkg = foregroundPkg()
                if (pkg.isNotEmpty() && pkg != packageName) fps = fpsFor(pkg)
                cpu = readCpu()
            } catch (e: Throwable) {
            }
            h.post {
                val txt = if (fps >= 0) "$fps" else "--"
                fpsV?.text = txt
                cpuV?.text = if (cpu >= 0) "$cpu%" else "--"
                pillFps?.text = "FPS $txt"
                pillFps?.setTextColor(
                    when {
                        fps >= 50 -> Tema.GREEN
                        fps >= 30 -> Tema.AMBER
                        fps >= 0 -> Tema.RED
                        else -> Tema.MUTED
                    }
                )
            }
            busy = false
        }
    }

    private fun foregroundPkg(): String {
        val usm = getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val from = if (lastQuery == 0L) now - 6 * 3600_000L else lastQuery - 2000L
        lastQuery = now
        val ev = usm.queryEvents(from, now)
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND &&
                e.packageName !in ignore && !e.packageName.contains("inputmethod")
            ) current = e.packageName
        }
        return current
    }

    private fun fpsOf(layer: String): Int {
        val out = Sh.run("dumpsys SurfaceFlinger --latency '$layer'").second.lines()
        val ts = out.drop(1)
            .mapNotNull { it.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() }
            .filter { it > 0 && it < Long.MAX_VALUE }
        if (ts.size < 3) return -1
        val newest = ts.max()
        if (System.nanoTime() - newest > 2_000_000_000L) return 0
        val win = ts.filter { it >= newest - 1_000_000_000L }
        val span = win.max() - win.min()
        return if (win.size > 2 && span > 0) Math.round((win.size - 1) * 1e9 / span).toInt() else -1
    }

    private fun fpsFor(pkg: String): Int {
        var fps = -1
        if (goodLayer.isNotEmpty() && goodPkg == pkg) fps = fpsOf(goodLayer)
        if (fps < 0) {
            val c = Sh.run("dumpsys SurfaceFlinger --list").second.lines()
                .map { it.trim() }
                .filter { it.contains(pkg) }
                .sortedBy { if (it.contains("SurfaceView")) 0 else 1 }
                .take(4)
            for (l in c) {
                val f = fpsOf(l)
                if (f >= 0) {
                    fps = f
                    goodLayer = l
                    goodPkg = pkg
                    break
                }
            }
        }
        return fps
    }

    private fun readCpu(): Int {
        val line = Sh.run("head -n 1 /proc/stat").second
        val p = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (p.size < 5) return -1
        val idle = p[3] + p[4]
        val total = p.take(8).sum()
        val pct = if (lastTotal > 0L && total > lastTotal) {
            (100L * ((total - lastTotal) - (idle - lastIdle)) / (total - lastTotal)).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        lastTotal = total
        lastIdle = idle
        return pct
    }

    // ---------------------------------------------------------------- fim

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        closeAllWins()
        if (recording) {
            thread { try { Sh.run("pkill -2 screenrecord") } catch (e: Throwable) {} }
        }
        try {
            hud?.let { wm.removeView(it) }
        } catch (e: Throwable) {
        }
        hud = null
        super.onDestroy()
    }
}

/** Botão hexagonal estilo Game Hub: ícone (ou texto) dentro, nome embaixo, acende quando ligado. */
class HexView(ctx: Context, private val icon: String, private val name: String) : View(ctx) {
    var active = false
        set(value) {
            field = value
            invalidate()
        }
    var badge: String? = null
        set(value) {
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init {
        line.style = Paint.Style.STROKE
        line.strokeWidth = ctx.dp(2).toFloat()
        txt.textAlign = Paint.Align.CENTER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(context.dp(62), context.dp(76))
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = context.dp(27).toFloat()
        val r = context.dp(24).toFloat()
        path.reset()
        for (i in 0 until 6) {
            val a = Math.toRadians((60 * i - 90).toDouble())
            val x = cx + (r * Math.cos(a)).toFloat()
            val y = cy + (r * Math.sin(a)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()

        fill.color = if (active) Tema.RED else Color.parseColor("#2A121A")
        c.drawPath(path, fill)
        line.color = if (active) Color.parseColor("#FF7A8C") else Color.parseColor("#7A1A2D")
        c.drawPath(path, line)

        // ícone ou texto (badge) no centro
        val b = badge
        txt.color = Color.WHITE
        txt.isFakeBoldText = b != null
        txt.textSize = context.dp(if (b != null) 14 else 20).toFloat()
        val fm = txt.fontMetrics
        c.drawText(b ?: icon, cx, cy - (fm.ascent + fm.descent) / 2f, txt)

        // nome embaixo
        txt.isFakeBoldText = false
        txt.color = if (active) Color.WHITE else Tema.MUTED
        txt.textSize = context.dp(10).toFloat()
        while (txt.measureText(name) > width - context.dp(2) && txt.textSize > context.dp(7)) {
            txt.textSize = txt.textSize - 1f
        }
        c.drawText(name, cx, height - context.dp(6).toFloat(), txt)
    }
}

/** ScrollView que não passa de uma altura máxima (pra o painel caber na tela deitada). */
class MaxHScroll(ctx: Context, private val maxH: Int) : ScrollView(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
    }
}
