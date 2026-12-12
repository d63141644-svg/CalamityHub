package com.calamity.hub

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tela da Tyna: liberar permissões, escolher a voz e ligar a leitura de mensagens. */
class TynaActivity : Activity() {
    private lateinit var talker: TynaTalker
    private lateinit var cmds: TynaCommands
    private lateinit var log: TextView
    private lateinit var onBtn: Button
    private lateinit var quietBtn: Button

    private fun prefs() = getSharedPreferences("hub", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        talker = TynaTalker(this)
        cmds = TynaCommands(this, talker)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 40)
            setBackgroundColor(Color.parseColor("#101418"))
        }
        root.addView(TextView(this).apply {
            text = "Tyna"
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "Avisa quando chega mensagem do WhatsApp e lê se você disser sim."
            textSize = 14f
            setTextColor(Color.parseColor("#9FD3FF"))
            setPadding(0, 16, 0, 24)
        })

        root.addView(btn("🎙 Falar com a Tyna agora") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                log.text = "Antes, libere o microfone (botão 3)."
            } else {
                log.text = "A Tyna está ouvindo... Diga por exemplo: abrir YouTube, ligar turbo, limpar RAM."
                cmds.start()
            }
        })
        root.addView(btn("1. Liberar configurações restritas") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
            log.text = "Toque nos três pontinhos (⋮) e em 'Permitir configurações restritas'."
        })
        root.addView(btn("2. Liberar acesso às notificações") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            log.text = "Ache 'Calamity Hub (Tyna)' na lista e ligue a chave."
        })
        root.addView(btn("3. Liberar o microfone") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
        })
        root.addView(btn("4. Escolher a voz da Tyna") { pickVoice() })
        root.addView(btn("5. Testar (simular uma mensagem)") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                log.text = "Antes, libere o microfone (botão 3)."
            } else {
                log.text = "A Tyna vai falar. Responda 'sim' ou 'não' depois da pergunta."
                talker.askAndRead("Teste", "Esta é uma mensagem de teste. A Tyna está funcionando.")
            }
        })

        onBtn = btn("") {
            prefs().edit().putBoolean("tyna_on", !prefs().getBoolean("tyna_on", false)).apply()
            updateTexts()
        }
        root.addView(onBtn)
        quietBtn = btn("") {
            prefs().edit().putBoolean("tyna_quiet", !prefs().getBoolean("tyna_quiet", true)).apply()
            updateTexts()
        }
        root.addView(quietBtn)

        log = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#C8FFC8"))
            setPadding(0, 32, 0, 0)
        }
        root.addView(log)
        setContentView(ScrollView(this).apply { addView(root) })
        updateTexts()
    }

    override fun onDestroy() {
        talker.shutdown()
        super.onDestroy()
    }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun updateTexts() {
        onBtn.text = "Tyna lendo mensagens: " + if (prefs().getBoolean("tyna_on", false)) "ON ✔" else "OFF"
        quietBtn.text = "Tyna calada durante jogos: " + if (prefs().getBoolean("tyna_quiet", true)) "ON ✔" else "OFF"
    }

    private fun pickVoice() {
        log.text = "Carregando as vozes..."
        talker.onReady {
            val vs = talker.ptVoices()
            if (vs.isEmpty()) {
                log.text = "Nenhuma voz em português encontrada. Veja em Configurações → Idioma → Saída de texto para fala."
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
                    log.text = "Voz escolhida: ${vs[i].name}"
                }
                .setNegativeButton("Fechar", null)
                .show()
        }
    }
}
