package com.calamity.hub

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Tyna sempre ouvindo: fica de ouvidos abertos e, quando você diz "Tyna ...",
 * executa o comando (abrir/fechar app, apagar a tela, YouTube, Turbo, RAM).
 * Funciona com o Hub fechado.
 */
class TynaService : Service() {
    companion object {
        const val ACTION_STOP = "com.calamity.hub.TYNA_STOP"
        private const val NOTIF_ID = 2
    }

    private val main = Handler(Looper.getMainLooper())
    private var talker: TynaTalker? = null
    private var cmds: TynaCommands? = null
    private var recognizer: SpeechRecognizer? = null
    private var wake: PowerManager.WakeLock? = null
    private var dog: Runnable? = null
    private var alive = false
    private var listening = false
    private var session = 0
    private var errors = 0

    private val loopRun = Runnable { loop() }

    /** Outra conversa (ou o aviso de WhatsApp) vai usar o microfone: larga ele. */
    private val release: () -> Unit = { main.post { stopRecognizer(); again(1000L) } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            val n = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Throwable) {
            stopSelf()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            getSharedPreferences("hub", MODE_PRIVATE).edit().putBoolean("tyna_always", false).apply()
            stopSelf()
            return
        }

        alive = true
        val t = TynaTalker(this)
        talker = t
        cmds = TynaCommands(this, t)
        TynaTalker.interrupt = release

        try {
            val pm = getSystemService(PowerManager::class.java)
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "calamity:tyna").also { it.acquire() }
        } catch (e: Throwable) {
        }

        // dá um tempinho para a voz da Tyna carregar
        again(1500L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences("hub", MODE_PRIVATE).edit().putBoolean("tyna_always", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false
        main.removeCallbacks(loopRun)
        stopRecognizer()
        if (TynaTalker.interrupt === release) TynaTalker.interrupt = null
        try {
            wake?.let { if (it.isHeld) it.release() }
        } catch (e: Throwable) {
        }
        wake = null
        talker?.shutdown()
        talker = null
        cmds = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("tyna", "Tyna", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, TynaService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "tyna")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Tyna está ouvindo")
            .setContentText("Diga \"Tyna\" e um comando")
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Parar", stop)
            .setOngoing(true)
            .build()
    }

    // ---------- laço de escuta ----------

    private fun again(ms: Long) {
        if (!alive) return
        main.removeCallbacks(loopRun)
        main.postDelayed(loopRun, ms)
    }

    private fun loop() {
        if (!alive) return
        val t = talker ?: return
        if (listening) return
        // espera enquanto a Tyna fala ou conversa, para não ouvir a própria voz
        if (t.busy || System.currentTimeMillis() < TynaTalker.quietUntil) {
            again(600L)
            return
        }
        listenForWake()
    }

    private fun stopRecognizer() {
        session++
        dog?.let { main.removeCallbacks(it) }
        dog = null
        try {
            recognizer?.destroy()
        } catch (e: Throwable) {
        }
        recognizer = null
        listening = false
    }

    private fun listenForWake() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            again(15000L)
            return
        }
        val my = ++session
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        listening = true

        fun finish(heard: String, err: Int) {
            if (my != session) return
            stopRecognizer()
            onHeard(heard, err)
        }

        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                finish("", error)
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                finish(list?.joinToString(" ") ?: "", 0)
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val d = Runnable { finish("", SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }
        dog = d
        main.postDelayed(d, 12000L)

        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        try {
            r.startListening(i)
        } catch (e: Throwable) {
            finish("", SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun onHeard(heard: String, err: Int) {
        if (!alive) return
        val c = cmds
        val t = talker
        if (c == null || t == null) return

        if (heard.isNotEmpty() && c.hasWake(heard)) {
            errors = 0
            if (!t.begin()) {
                again(700L)
                return
            }
            if (c.afterWake(heard).isEmpty()) {
                // só chamou "Tyna": ela responde e ouve o comando
                t.say("Pode falar.") {
                    t.listenOnce { h -> c.handle(h) { t.end(); again(800L) } }
                }
            } else {
                // "Tyna, abrir YouTube": já vem com o comando
                c.handle(heard) { t.end(); again(800L) }
            }
            return
        }

        // silêncio e "não entendi" são normais; erro de verdade espera mais
        val hard = err != 0 &&
            err != SpeechRecognizer.ERROR_NO_MATCH &&
            err != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        if (hard) errors++ else errors = 0
        again(if (hard) minOf(1000L * errors, 10000L) else 250L)
    }
}
