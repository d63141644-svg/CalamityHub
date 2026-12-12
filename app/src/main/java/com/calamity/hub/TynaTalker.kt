package com.calamity.hub

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/** Voz e escuta da Tyna: fala em voz alta e ouve um "sim" ou "não". */
class TynaTalker(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private val queue = mutableListOf<() -> Unit>()
    private var recognizer: SpeechRecognizer? = null

    @Volatile
    var busy = false
        private set

    companion object {
        /** Até quando a escuta contínua deve ficar quieta (a Tyna está falando ou conversando). */
        @Volatile
        var quietUntil = 0L

        /** A escuta contínua se registra aqui para largar o microfone quando outra conversa começa. */
        @Volatile
        var interrupt: (() -> Unit)? = null
    }

    init {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    applyVoice()
                    val todo = queue.toList()
                    queue.clear()
                    todo.forEach { it() }
                }
            }
        }
    }

    private fun applyVoice() {
        val t = tts ?: return
        t.setLanguage(Locale("pt", "BR"))
        val name = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("tyna_voice", null)
        if (name != null) {
            val v = t.voices?.firstOrNull { it.name == name }
            if (v != null) t.setVoice(v)
        }
    }

    /** Roda a ação quando a voz estiver pronta. */
    fun onReady(f: () -> Unit) {
        main.post {
            if (ready) f() else queue.add(f)
        }
    }

    fun ptVoices(): List<Voice> {
        val all = tts?.voices ?: return emptyList()
        return all.filter { it.locale.language == "pt" }.sortedBy { it.name }
    }

    fun setVoiceByName(name: String) {
        ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putString("tyna_voice", name).apply()
        main.post { applyVoice() }
    }

    fun say(text: String, then: (() -> Unit)? = null) {
        quietUntil = maxOf(quietUntil, System.currentTimeMillis() + text.length * 70L + 2500L)
        onReady {
            val id = "u" + System.nanoTime()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == id) main.post { then?.invoke() }
                }

                override fun onError(utteranceId: String?) {
                    if (utteranceId == id) main.post { then?.invoke() }
                }
            })
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        }
    }

    /** Começa uma conversa. Devolve false se a Tyna já está ocupada. */
    fun begin(): Boolean {
        if (busy) return false
        busy = true
        quietUntil = System.currentTimeMillis() + 30_000L
        interrupt?.invoke()
        return true
    }

    /** Termina a conversa. */
    fun end() {
        busy = false
        quietUntil = System.currentTimeMillis() + 600L
    }

    /** Ouve uma vez e devolve o que foi dito. */
    fun listenOnce(cb: (String) -> Unit) = listen(cb)

    /** Ouve por até 8 segundos e devolve o texto ("" se não ouviu nada). */
    private fun listen(cb: (String) -> Unit) {
        main.post {
            if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                cb("")
                return@post
            }
            val r = SpeechRecognizer.createSpeechRecognizer(ctx)
            recognizer = r
            var finished = false
            fun finish(s: String) {
                if (finished) return
                finished = true
                try { r.destroy() } catch (e: Throwable) {}
                recognizer = null
                cb(s)
            }
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { finish("") }
                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    finish(list?.joinToString(" ") ?: "")
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            try {
                r.startListening(i)
            } catch (e: Throwable) {
                finish("")
                return@post
            }
            main.postDelayed({ finish("") }, 8000L)
        }
    }

    /** Avisa da mensagem, pergunta se quer ouvir e lê se você disser sim. */
    fun askAndRead(sender: String, message: String, done: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        quietUntil = System.currentTimeMillis() + 40_000L
        interrupt?.invoke()
        val end: () -> Unit = {
            busy = false
            quietUntil = System.currentTimeMillis() + 600L
            done?.invoke()
        }
        say("Você recebeu uma mensagem de $sender. Quer que eu leia?") {
            listen { heard ->
                val h = heard.lowercase(Locale.ROOT)
                val no = listOf("não", "nao", "deixa", "depois").any { h.contains(it) }
                val yes = listOf("sim", "leia", "pode", "quero", "claro", "bora", "manda", "lê").any { h.contains(it) }
                if (h.isEmpty() || no || !yes) {
                    end()
                } else {
                    val body = if (message.length > 400) message.take(400) + "..." else message
                    say("$sender disse: $body") { end() }
                }
            }
        }
    }

    fun shutdown() {
        try { tts?.stop() } catch (e: Throwable) {}
        try { tts?.shutdown() } catch (e: Throwable) {}
        try { recognizer?.destroy() } catch (e: Throwable) {}
        tts = null
        recognizer = null
        busy = false
    }
}
