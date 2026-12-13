package com.calamity.hub

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tela da Tyna: escuta em segundo plano, permissões, voz e leitura de mensagens. */
class TynaActivity : Activity() {
    private lateinit var talker: TynaTalker
    private lateinit var cmds: TynaCommands
    private lateinit var logCard: LinearLayout
    private lateinit var log: TextView
    private lateinit var listenRow: SwitchRow
    private lateinit var readRow: SwitchRow
    private lateinit var quietRow: SwitchRow
    private lateinit var wakeStatus: TextView
    private var testEngine: WakeEngine? = null

    private fun prefs() = getSharedPreferences("hub", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Tema.BG_TOP
        window.navigationBarColor = Tema.BG_BOTTOM
        talker = TynaTalker(this)
        cmds = TynaCommands(this, talker)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(24), dp(20), dp(32))

        val back = chip("←  Voltar") { finish() }
        root.addView(
            back,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(label("Tyna", 28f, Tema.TEXT, true), params(14))
        root.addView(
            label(
                "Ouve você, abre apps e avisa quando chega mensagem do WhatsApp.",
                13f, Tema.MUTED
            ),
            params(4)
        )

        logCard = card()
        logCard.visibility = View.GONE
        log = label("", 13f, Color.parseColor("#C8FFC8"))
        log.typeface = Typeface.MONOSPACE
        log.setTextIsSelectable(true)
        logCard.addView(log)
        root.addView(logCard, params(14))

        // ---- escuta ----
        root.addView(sectionTitle("Escuta"))
        val listen = card()
        listenRow = switchRow("Sempre ouvindo", "Diga \"Tyna\" mesmo com o Hub fechado") { }
        listenRow.onToggle = { on -> setListening(on) }
        listen.addView(listenRow.view)
        listen.addView(
            solidButton("🎙  Falar com a Tyna agora") {
                if (!TynaControl.hasMic(this)) {
                    showLog("Antes, libere o microfone (passo 3).")
                } else {
                    showLog("A Tyna está ouvindo... Diga por exemplo: abrir YouTube, ligar turbo, limpar RAM.")
                    cmds.start()
                }
            },
            params(10)
        )
        root.addView(listen, params())

        // ---- mensagens ----
        root.addView(sectionTitle("Mensagens do WhatsApp"))
        val msgs = card()
        readRow = switchRow("Avisar e ler mensagens", "A Tyna pergunta se você quer ouvir") { }
        readRow.onToggle = { on -> prefs().edit().putBoolean("tyna_on", on).apply() }
        msgs.addView(readRow.view)
        msgs.addView(divider())
        quietRow = switchRow("Calada durante jogos", "Não avisa nada enquanto você joga") { }
        quietRow.onToggle = { on -> prefs().edit().putBoolean("tyna_quiet", on).apply() }
        msgs.addView(quietRow.view)
        root.addView(msgs, params())

        // ---- passo a passo ----
        root.addView(sectionTitle("Primeira vez: passo a passo"))
        root.addView(
            ghostButton("1.  Liberar configurações restritas") {
                openSettings(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
                showLog("Toque nos três pontinhos (⋮) e em 'Permitir configurações restritas'.")
            },
            params()
        )
        root.addView(
            ghostButton("2.  Liberar acesso às notificações") {
                openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                showLog("Ache 'Calamity Hub (Tyna)' na lista e ligue a chave.")
            },
            params(8)
        )
        root.addView(
            ghostButton("3.  Liberar o microfone") {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            },
            params(8)
        )
        root.addView(ghostButton("4.  Escolher a voz da Tyna") { pickVoice() }, params(8))
        root.addView(
            ghostButton("5.  Testar (simular uma mensagem)") {
                if (!TynaControl.hasMic(this)) {
                    showLog("Antes, libere o microfone (passo 3).")
                } else {
                    showLog("A Tyna vai falar. Responda 'sim' ou 'não' depois da pergunta.")
                    talker.askAndRead("Teste", "Esta é uma mensagem de teste. A Tyna está funcionando.")
                }
            },
            params(8)
        )
        root.addView(
            ghostButton("6.  Liberar bateria (não deixar o sistema matar a Tyna)") {
                openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                showLog("Procure 'Calamity Hub' e escolha 'Sem restrições' ou 'Não otimizar'.")
            },
            params(8)
        )

        // ---- detector offline ----
        root.addView(sectionTitle("Detector offline (tira o bip)"))
        val off = card()
        wakeStatus = label("", 13f, Tema.MUTED)
        off.addView(wakeStatus)
        off.addView(solidButton("7.  Baixar detector offline (≈31 MB)") { downloadWake() }, params(10))
        off.addView(ghostButton("Testar: diga \"Tyna\"") { testWake() }, params(8))
        off.addView(ghostButton("Remover detector offline") { removeWake() }, params(8))
        root.addView(off, params())

        val scroll = ScrollView(this)
        scroll.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Tema.BG_TOP, Tema.BG_BOTTOM)
        )
        scroll.isFillViewport = true
        scroll.addView(root)
        setContentView(scroll)
        syncSwitches()
        syncWake()
    }

    override fun onResume() {
        super.onResume()
        syncSwitches()
        // Hub na tela: o Android deixa o microfone em segundo plano ligar.
        if (TynaControl.wanted(this) && TynaControl.hasMic(this) && !TynaControl.running(this)) {
            TynaControl.start(this)
        }
    }

    override fun onDestroy() {
        testEngine?.release()
        testEngine = null
        talker.shutdown()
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
            if (ok) setListening(true) else showLog("Sem o microfone a Tyna não consegue ouvir.")
        } else if (requestCode == 7) {
            showLog(if (ok) "Microfone liberado." else "Sem o microfone a Tyna não consegue ouvir.")
        }
        syncSwitches()
    }

    private fun setListening(on: Boolean) {
        if (!on) {
            TynaControl.stop(this)
            showLog("Tyna parou de ouvir em segundo plano.")
            return
        }
        if (!TynaControl.hasMic(this)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 8)
            listenRow.view.post { listenRow.set(false) }
            return
        }
        if (TynaControl.start(this)) {
            showLog(
                "Tyna ouvindo em segundo plano. Diga: \"Tyna, abrir YouTube\".\n" +
                    "Se o celular matar a Tyna, faça o passo 6."
            )
        } else {
            showLog("Não consegui iniciar a Tyna.")
            listenRow.view.post { listenRow.set(false) }
        }
    }

    private fun syncSwitches() {
        listenRow.set(TynaControl.wanted(this))
        readRow.set(prefs().getBoolean("tyna_on", false))
        quietRow.set(prefs().getBoolean("tyna_quiet", true))
    }

    private fun syncWake() {
        wakeStatus.text = if (WakeModel.ready(this)) {
            "Instalado. A Tyna escuta offline, sem bip. Usa cerca de 300 MB de memória."
        } else {
            "Não instalado. A Tyna usa o reconhecimento do Google, com bip. Baixe no Wi-Fi."
        }
    }

    private fun restartTyna() {
        if (TynaControl.running(this)) {
            TynaControl.stop(this)
            TynaControl.start(this)
        }
    }

    private fun downloadWake() {
        if (WakeModel.ready(this)) {
            showLog("O detector offline já está instalado.")
            return
        }
        showLog("Baixando... (use o Wi-Fi, são cerca de 31 MB). Não saia desta tela.")
        WakeModel.download(this, { showLog(it) }) { ok, msg ->
            showLog(msg)
            syncWake()
            if (ok) restartTyna()
        }
    }

    private fun removeWake() {
        testEngine?.release()
        testEngine = null
        WakeModel.delete(this)
        syncWake()
        showLog("Detector offline removido. A Tyna volta a usar o Google.")
        restartTyna()
    }

    private fun testWake() {
        if (!WakeModel.ready(this)) {
            showLog("Baixe o detector primeiro (botão 7).")
            return
        }
        if (!TynaControl.hasMic(this)) {
            showLog("Antes, libere o microfone (passo 3).")
            return
        }
        if (TynaControl.running(this)) {
            showLog("Desligue o \"Sempre ouvindo\" antes de testar.")
            return
        }
        testEngine?.release()
        val e = WakeEngine(this)
        testEngine = e
        showLog("Carregando o detector... (alguns segundos)")
        e.prepare { ok ->
            if (!ok) {
                showLog("Não consegui carregar o detector.")
                e.release()
                return@prepare
            }
            showLog("Pode falar: diga \"Tyna\" (15 segundos)")
            val timeout = Runnable {
                e.stop()
                showLog("Não ouvi \"Tyna\". Última coisa que ouvi: ${e.lastText.ifEmpty { "nada" }}")
                e.release()
            }
            window.decorView.postDelayed(timeout, 15000L)
            val started = e.listen(
                onWake = {
                    window.decorView.removeCallbacks(timeout)
                    showLog("Ouvi \"Tyna\"! O detector está funcionando.")
                    e.release()
                },
                onFail = {
                    window.decorView.removeCallbacks(timeout)
                    showLog("Falhou ao usar o microfone.")
                    e.release()
                }
            )
            if (!started) {
                window.decorView.removeCallbacks(timeout)
                showLog("Não consegui iniciar a escuta.")
                e.release()
            }
        }
    }

    private fun showLog(msg: String) {
        log.text = msg
        logCard.visibility = View.VISIBLE
    }

    private fun openSettings(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Throwable) {
            showLog("Não consegui abrir essa tela de configurações.")
        }
    }

    private fun pickVoice() {
        showLog("Carregando as vozes...")
        talker.onReady {
            val vs = talker.ptVoices()
            if (vs.isEmpty()) {
                showLog("Nenhuma voz em português encontrada. Veja em Configurações → Idioma → Saída de texto para fala.")
                return@onReady
            }
            val names = vs.map { v ->
                v.name + if (v.isNetworkConnectionRequired) " (online)" else ""
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Toque numa voz para ouvir")
                .setItems(names) { _, i ->
                    talker.setVoiceByName(vs[i].name)
                    talker.say("Oi, eu sou a Tyna. Essa é a minha voz.")
                    showLog("Voz escolhida: ${vs[i].name}")
                }
                .setNegativeButton("Fechar", null)
                .show()
        }
    }
}

// FIM TynaActivity.kt
