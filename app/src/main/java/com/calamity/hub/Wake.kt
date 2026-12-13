package com.calamity.hub

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/** Modelo de voz offline (Vosk, português, ~31 MB). Baixado uma vez para o celular. */
object WakeModel {
    private const val ZIP_NAME = "vosk-model-small-pt-0.3.zip"
    private val URLS = listOf(
        "https://alphacephei.com/vosk/models/$ZIP_NAME",
        "https://huggingface.co/rhasspy/vosk-models/resolve/main/pt/$ZIP_NAME",
        "https://github.com/princess-myra/retone-releases/releases/download/vosk-models-v1/model-pt-pt-v1.0.0.zip"
    )

    // Como "Tyna" soa em português. Só entram as que existem no vocabulário do modelo.
    private val CANDIDATES = listOf("tina", "taina", "tiana", "tayna", "tyna", "thaina", "tainá")

    fun dir(ctx: Context) = File(ctx.filesDir, "vosk-pt")

    fun ready(ctx: Context) = File(dir(ctx), "am/final.mdl").isFile

    fun delete(ctx: Context) {
        dir(ctx).deleteRecursively()
    }

    fun wakeWords(ctx: Context): List<String> {
        val f = dir(ctx).walkTopDown().firstOrNull { it.isFile && it.name == "words.txt" }
            ?: return CANDIDATES
        val found = HashSet<String>()
        f.bufferedReader().useLines { lines ->
            for (l in lines) {
                val w = l.substringBefore(' ')
                if (w in CANDIDATES) found.add(w)
            }
        }
        return CANDIDATES.filter { it in found }
    }

    /** Baixa e instala em segundo plano. Tenta cada fonte até uma funcionar. */
    fun download(ctx: Context, onProgress: (String) -> Unit, onDone: (Boolean, String) -> Unit) {
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        thread {
            val zip = File(app.cacheDir, ZIP_NAME)
            val tmp = File(app.filesDir, "vosk-tmp")
            var ok = false
            val notes = ArrayList<String>()
            try {
                for ((i, u) in URLS.withIndex()) {
                    try {
                        main.post { onProgress("Baixando (fonte ${i + 1} de ${URLS.size})...") }
                        fetch(u, zip) { pct -> main.post { onProgress("Baixando... $pct%") } }
                        if (zip.length() < 20_000_000L) {
                            notes.add("fonte ${i + 1}: arquivo pequeno demais (${zip.length()} bytes)")
                            continue
                        }
                        main.post { onProgress("Instalando o modelo...") }
                        tmp.deleteRecursively()
                        tmp.mkdirs()
                        unzip(zip, tmp)
                        val root = tmp.walkTopDown()
                            .firstOrNull { it.isDirectory && File(it, "am/final.mdl").isFile }
                        if (root == null) {
                            notes.add("fonte ${i + 1}: modelo não reconhecido (${peek(tmp)})")
                            continue
                        }
                        dir(app).deleteRecursively()
                        if (!root.renameTo(dir(app))) root.copyRecursively(dir(app), true)
                        if (ready(app)) {
                            ok = true
                            break
                        }
                        notes.add("fonte ${i + 1}: instalação incompleta")
                    } catch (e: Throwable) {
                        notes.add("fonte ${i + 1}: ${e.message ?: e.javaClass.simpleName}")
                    }
                }
            } finally {
                zip.delete()
                tmp.deleteRecursively()
            }
            val msg = if (ok) {
                "Detector offline instalado."
            } else {
                "Não consegui instalar.\n" + notes.joinToString("\n")
            }
            main.post { onDone(ok, msg) }
        }
    }

    /** Primeiros nomes de arquivo do zip, para diagnóstico. */
    private fun peek(dir: File): String =
        dir.walkTopDown().maxDepth(3).filter { it != dir }.take(10)
            .joinToString(", ") { it.relativeTo(dir).path }

    private fun fetch(url: String, out: File, progress: (Int) -> Unit) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "CalamityHub")
        try {
            if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            var done = 0L
            var last = -1
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != last && p % 5 == 0) {
                                last = p
                                progress(p)
                            }
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun unzip(zip: File, dest: File) {
        val base = dest.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val f = File(dest, e.name)
                if (!f.canonicalPath.startsWith(base)) throw SecurityException("zip inválido")
                if (e.isDirectory) {
                    f.mkdirs()
                } else {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { zin.copyTo(it) }
                }
            }
        }
    }
}

/** Fica ouvindo só a palavra "Tyna", offline: sem internet, sem bip do Google. */
class WakeEngine(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var rec: Recognizer? = null
    private var words: Set<String> = emptySet()
    private var worker: Thread? = null

    @Volatile private var running = false
    @Volatile var ready = false
        private set
    @Volatile var lastText = ""
        private set

    /** Carrega o modelo (leva alguns segundos). onDone(true) se dá para usar. */
    fun prepare(onDone: (Boolean) -> Unit) {
        if (ready) {
            onDone(true)
            return
        }
        thread {
            val ok = try {
                val w = WakeModel.wakeWords(ctx)
                if (w.isEmpty()) {
                    false
                } else {
                    val arr = JSONArray()
                    for (x in w) arr.put(x)
                    arr.put("[unk]")
                    val m = Model(WakeModel.dir(ctx).absolutePath)
                    val r = Recognizer(m, 16000f, arr.toString())
                    model = m
                    rec = r
                    words = w.toSet()
                    true
                }
            } catch (e: Throwable) {
                false
            }
            ready = ok
            main.post { onDone(ok) }
        }
    }

    /**
     * Escuta até ouvir "Tyna". onWake e onFail voltam na thread principal.
     * Devolve false se não pôde começar.
     */
    @SuppressLint("MissingPermission")
    fun listen(onWake: () -> Unit, onFail: () -> Unit): Boolean {
        val r = rec
        if (!ready || r == null || running) return false
        running = true
        lastText = ""
        worker = thread(name = "tyna-wake") {
            var audio: AudioRecord? = null
            var woke = false
            var failed = false
            try {
                val min = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                val a = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, 32000)
                )
                audio = a
                if (a.state != AudioRecord.STATE_INITIALIZED) throw RuntimeException("microfone ocupado")
                a.startRecording()
                if (a.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw RuntimeException("microfone bloqueado")
                }
                r.reset()
                val buf = ShortArray(3200) // 0,2 s de áudio
                var mute = 0
                while (running) {
                    val n = a.read(buf, 0, buf.size)
                    if (n < 0) throw RuntimeException("erro ao ler o microfone ($n)")
                    if (n == 0) continue
                    // o Android entrega silêncio total quando bloqueia o microfone em segundo plano
                    var silent = true
                    for (i in 0 until n) {
                        if (buf[i].toInt() != 0) {
                            silent = false
                            break
                        }
                    }
                    if (silent) mute++ else mute = 0
                    if (mute > 50) throw RuntimeException("microfone silenciado pelo sistema")
                    if (r.acceptWaveForm(buf, n)) {
                        val text = JSONObject(r.result).optString("text")
                        if (text.isNotEmpty()) lastText = text
                        if (text.split(' ').any { it in words }) {
                            woke = true
                            break
                        }
                    }
                }
            } catch (e: Throwable) {
                failed = running
            }
            try { audio?.stop() } catch (e: Throwable) {}
            try { audio?.release() } catch (e: Throwable) {}
            running = false
            if (woke) main.post(onWake) else if (failed) main.post(onFail)
        }
        return true
    }

    /** Para de ouvir e devolve o microfone. */
    fun stop() {
        running = false
        val w = worker
        worker = null
        if (w != null && w !== Thread.currentThread()) {
            try { w.join(1500) } catch (e: InterruptedException) {}
        }
    }

    /** Para e libera a memória do modelo. */
    fun release() {
        stop()
        try { rec?.close() } catch (e: Throwable) {}
        try { model?.close() } catch (e: Throwable) {}
        rec = null
        model = null
        ready = false
    }
}

// FIM Wake.kt
