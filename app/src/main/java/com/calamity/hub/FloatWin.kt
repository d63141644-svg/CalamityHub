package com.calamity.hub

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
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

/** Um app que pode abrir numa janela flutuante. */
data class AppSpec(
    val id: String,
    val name: String,
    val icon: String,
    val url: String,
    val desktop: Boolean,   // usa o site em modo computador (WhatsApp Web)
    val wide: Boolean       // janela deitada 16:9 (vídeo) ou em pé (redes sociais)
)

object Apps {
    val list = listOf(
        AppSpec("yt", "YouTube", "▶", "https://m.youtube.com", false, true),
        AppSpec("wa", "WhatsApp", "💬", "https://web.whatsapp.com", true, false),
        AppSpec("ig", "Instagram", "📷", "https://www.instagram.com", false, false),
        AppSpec("fb", "Facebook", "👥", "https://m.facebook.com", false, false),
        AppSpec("tt", "TikTok", "🎵", "https://www.tiktok.com", false, false)
    )
}

private const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Safari/537.36"

/**
 * Janela flutuante com um site dentro. Dá pra abrir várias ao mesmo tempo.
 * Barra: arrastar, voltar, teclado, transparência, minimizar, fechar. Canto: redimensionar.
 */
class FloatWin(
    private val ctx: Context,
    private val wm: WindowManager,
    val spec: AppSpec,
    private val index: Int,
    private val onClosed: (FloatWin) -> Unit
) {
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

    private fun dp(v: Int) = ctx.dp(v)

    private fun screen(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val d = ctx.resources.displayMetrics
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
        val v = TextView(ctx)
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

    fun show() {
        val (sw, sh) = screen()
        if (spec.wide) {
            normalW = (sw * 0.45f).toInt().coerceIn(dp(240), dp(460)).coerceAtMost(sw)
            normalH = (normalW * 9 / 16 + dp(36)).coerceAtMost(sh)
        } else {
            normalW = (sw * 0.40f).toInt().coerceIn(dp(240), dp(360)).coerceAtMost(sw)
            normalH = (sh * 0.80f).toInt().coerceIn(dp(260), dp(560)).coerceAtMost(sh)
        }

        val r = FrameLayout(ctx)
        panelBg = ctx.shape(Color.parseColor("#101012"), 10, Color.parseColor("#33242B"))
        r.background = panelBg

        val p = LinearLayout(ctx)
        p.orientation = LinearLayout.VERTICAL

        // ---- barra ----
        val b = LinearLayout(ctx)
        b.orientation = LinearLayout.HORIZONTAL
        b.gravity = Gravity.CENTER_VERTICAL
        b.setBackgroundColor(Color.parseColor("#1B1317"))

        val title = TextView(ctx)
        title.text = "  ${spec.icon} ${spec.name}"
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
        b.addView(barButton("✕") { close() })
        p.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        // ---- corpo com o WebView ----
        val body = FrameLayout(ctx)
        p.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        r.addView(
            p,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val w = WebView(ctx)
        w.setBackgroundColor(Color.BLACK)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        if (spec.desktop) w.settings.userAgentString = DESKTOP_UA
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
        val hd = TextView(ctx)
        hd.text = "◢"
        hd.setTextColor(Color.parseColor("#A99AA1"))
        hd.textSize = 16f
        hd.gravity = Gravity.BOTTOM or Gravity.END
        hd.setPadding(0, 0, dp(4), 0)
        var sx = 0f
        var sy = 0f
        var ow = 0
        var oh = 0
        hd.setOnTouchListener { _, ev ->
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
        r.addView(hd, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.END))

        // ---- bolinha (minimizado) ----
        val bb = TextView(ctx)
        bb.text = spec.icon
        bb.setTextColor(Color.WHITE)
        bb.textSize = 20f
        bb.gravity = Gravity.CENTER
        bb.background = ctx.shape(Tema.RED, 26)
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
        l.x = dp(16 + 28 * index)
        l.y = dp(56 + 28 * index)

        root = r
        panel = p
        bar = b
        handle = hd
        bubble = bb
        web = w
        lp = l
        wm.addView(r, l)
        w.loadUrl(spec.url)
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

    /** Minimizar deixa o WebView vivo (2dp, visível) atrás da bolinha, pra o som continuar. */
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

    fun close() {
        if (root == null) return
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
        onClosed(this)
    }
}
