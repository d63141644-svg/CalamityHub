package com.calamity.hub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Liga/desliga a janela flutuante do YouTube. */
object YoutubeControl {
    const val EXTRA_URL = "url"
    const val ACTION_STOP = "com.calamity.hub.YT_STOP"

    fun start(ctx: Context, url: String? = null): Boolean {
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
        val i = Intent(ctx, YoutubeFloatService::class.java)
        if (url != null) i.putExtra(EXTRA_URL, url)
        return try {
            ctx.startForegroundService(i)
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun stop(ctx: Context) {
        try {
            ctx.stopService(Intent(ctx, YoutubeFloatService::class.java))
        } catch (e: Throwable) {
        }
    }
}

class YoutubeFloatService : Service() {

    private lateinit var wm: WindowManager
    private var root: FrameLayout? = null
    private var panel: LinearLayout? = null
    private var bar: LinearLayout? = null
    private var handle: View? = null
    private var bubble: TextView? = null
    private var kbBtn: TextView? = null
    private var web: WebView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var panelBg: android.graphics.drawable.Drawable? = null

    private var normalW = 0
    private var normalH = 0
    private var minimized = false
    private var typing = false
    private var alphaStep = 0
    private val alphas = floatArrayOf(1f, 0.75f, 0.5f)

    private var fullView: View? = null
    private var fullCb: WebChromeClient.CustomViewCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel("yt", "YouTube flutuante", NotificationManager.IMPORTANCE_LOW)
            )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == YoutubeControl.ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(31, notif())
        if (root == null) show()
        intent?.getStringExtra(YoutubeControl.EXTRA_URL)?.let { web?.loadUrl(it) }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun notif(): Notification {
        val stop = PendingIntent.getService(
            this, 7,
            Intent(this, YoutubeFloatService::class.java).setAction(YoutubeControl.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, "yt")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("YouTube flutuante")
            .setContentText("Janela aberta por cima dos apps")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Fechar", stop)
            .build()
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

    private fun apply() {
        try {
            val r = root ?: return
            wm.updateViewLayout(r, lp)
        } catch (e: Throwable) {
        }
    }

    private fun barButton(t: String, onClick: () -> Unit): TextView {
        val v = TextView(this)
        v.text = t
        v.setTextColor(Color.WHITE)
        v.textSize = 15f
        v.gravity = Gravity.CENTER
        v.layoutParams = LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT)
        v.setOnClickListener { onClick() }
        return v
    }

    private fun dragListener(onTap: (() -> Unit)? = null): View.OnTouchListener {
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        return View.OnTouchListener { _, ev ->
            val l = lp ?: return@OnTouchListener true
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
                        apply()
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) onTap?.invoke()
            }
            true
        }
    }

    private fun show() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        wm = getSystemService(WindowManager::class.java)
        val (sw, sh) = screen()
        normalW = (sw * 0.55f).toInt().coerceIn(dp(240), dp(460)).coerceAtMost(sw)
        normalH = (normalW * 9 / 16 + dp(36)).coerceAtMost(sh)

        val r = FrameLayout(this)
        panelBg = shape(Color.parseColor("#101012"), 10, Color.parseColor("#33242B"))
        r.background = panelBg

        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL

        // ---- barra ----
        val b = LinearLayout(this)
        b.orientation = LinearLayout.HORIZONTAL
        b.gravity = Gravity.CENTER_VERTICAL
        b.setBackgroundColor(Color.parseColor("#1B1317"))

        val title = TextView(this)
        title.text = "  ▶ YouTube"
        title.setTextColor(Color.WHITE)
        title.textSize = 13f
        title.gravity = Gravity.CENTER_VERTICAL
        title.setOnTouchListener(dragListener())
        b.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        b.addView(barButton("◀") { web?.let { if (it.canGoBack()) it.goBack() } })
        val kb = barButton("⌨") { setTyping(!typing) }
        kbBtn = kb
        b.addView(kb)
        b.addView(barButton("◐") {
            alphaStep = (alphaStep + 1) % alphas.size
            lp?.alpha = alphas[alphaStep]
            apply()
        })
        b.addView(barButton("—") { minimize() })
        b.addView(barButton("✕") { stopSelf() })
        p.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        // ---- corpo com o WebView ----
        val body = FrameLayout(this)
        p.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        r.addView(
            p,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val w = WebView(this)
        w.setBackgroundColor(Color.BLACK)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullView = view
                fullCb = callback
                panel?.visibility = View.GONE
                handle?.visibility = View.GONE
                root?.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }

            override fun onHideCustomView() {
                closeFullscreen()
            }
        }
        body.addView(
            w,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // ---- canto de redimensionar ----
        val h = TextView(this)
        h.text = "◢"
        h.setTextColor(Color.parseColor("#A99AA1"))
        h.textSize = 16f
        h.gravity = Gravity.BOTTOM or Gravity.END
        h.setPadding(0, 0, dp(4), 0)
        var sx = 0f
        var sy = 0f
        var ow = 0
        var oh = 0
        h.setOnTouchListener { _, ev ->
            val l = lp
            if (l != null) {
                val (mw, mh) = screen()
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = ev.rawX; sy = ev.rawY; ow = l.width; oh = l.height
                    }
                    MotionEvent.ACTION_MOVE -> {
                        l.width = (ow + (ev.rawX - sx)).toInt().coerceIn(dp(200), mw)
                        l.height = (oh + (ev.rawY - sy)).toInt().coerceIn(dp(150), mh)
                        apply()
                    }
                    MotionEvent.ACTION_UP -> {
                        normalW = l.width
                        normalH = l.height
                    }
                }
            }
            true
        }
        r.addView(h, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.END))

        // ---- bolinha (minimizado) ----
        val bb = TextView(this)
        bb.text = "▶"
        bb.setTextColor(Color.WHITE)
        bb.textSize = 20f
        bb.gravity = Gravity.CENTER
        bb.background = shape(Tema.RED, 26)
        bb.visibility = View.GONE
        bb.setOnTouchListener(dragListener { restore() })
        r.addView(bb, FrameLayout.LayoutParams(dp(52), dp(52)))

        val l = WindowManager.LayoutParams(
            normalW,
            normalH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        l.gravity = Gravity.TOP or Gravity.START
        l.x = dp(16)
        l.y = dp(48)

        root = r
        panel = p
        bar = b
        handle = h
        bubble = bb
        web = w
        lp = l
        wm.addView(r, l)
        w.loadUrl("https://m.youtube.com")
    }

    /** Liga o teclado: a janela passa a receber foco só enquanto você digita. */
    private fun setTyping(on: Boolean) {
        val l = lp ?: return
        typing = on
        l.flags = if (on) {
            l.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            l.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        kbBtn?.setTextColor(if (on) Tema.RED else Color.WHITE)
        apply()
        if (on) web?.requestFocus()
    }

    /**
     * Minimizar deixa o WebView vivo (2dp, visível) escondido atrás da bolinha.
     * Assim o YouTube não entende que a página sumiu e o som continua.
     */
    private fun minimize() {
        val l = lp ?: return
        if (fullView != null || minimized) return
        minimized = true
        setTyping(false)
        bar?.visibility = View.GONE
        handle?.visibility = View.GONE
        bubble?.visibility = View.VISIBLE
        root?.background = null
        web?.layoutParams = FrameLayout.LayoutParams(dp(2), dp(2))
        l.width = dp(52)
        l.height = dp(52)
        apply()
    }

    private fun restore() {
        val l = lp ?: return
        if (!minimized) return
        minimized = false
        bar?.visibility = View.VISIBLE
        handle?.visibility = View.VISIBLE
        bubble?.visibility = View.GONE
        root?.background = panelBg
        web?.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        val (sw, sh) = screen()
        l.width = normalW
        l.height = normalH
        l.x = l.x.coerceIn(0, (sw - normalW).coerceAtLeast(0))
        l.y = l.y.coerceIn(0, (sh - normalH).coerceAtLeast(0))
        apply()
    }

    private fun closeFullscreen() {
        val v = fullView ?: return
        try {
            root?.removeView(v)
        } catch (e: Throwable) {
        }
        fullView = null
        try {
            fullCb?.onCustomViewHidden()
        } catch (e: Throwable) {
        }
        fullCb = null
        panel?.visibility = View.VISIBLE
        handle?.visibility = if (minimized) View.GONE else View.VISIBLE
    }

    override fun onDestroy() {
        closeFullscreen()
        try {
            root?.let { wm.removeView(it) }
        } catch (e: Throwable) {
        }
        try {
            (web?.parent as? ViewGroup)?.removeView(web)
            web?.destroy()
        } catch (e: Throwable) {
        }
        web = null
        root = null
        super.onDestroy()
    }
}
