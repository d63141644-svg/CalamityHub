package com.calamity.hub

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/** Parte "Meus jogos" da tela principal: lista de jogos, Otimizar/Reverter e ações em massa. */
class GamesPanel(private val a: MainActivity) {
    val view = LinearLayout(a)

    init {
        view.orientation = LinearLayout.VERTICAL
    }

    private fun prefs() = a.getSharedPreferences("hub", Context.MODE_PRIVATE)

    fun selected(): Set<String> = prefs().getStringSet("games", emptySet()) ?: emptySet()

    private fun optimizedSet(): Set<String> =
        prefs().getStringSet("opt_games", emptySet()) ?: emptySet()

    private fun appLabel(pkg: String): String = try {
        a.packageManager.getApplicationLabel(a.packageManager.getApplicationInfo(pkg, 0)).toString()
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
        rebuild()
    }

    fun rebuild() {
        view.removeAllViews()
        val list = selected().toList().sortedBy { appLabel(it).lowercase() }
        val opt = optimizedSet()
        if (list.isEmpty()) {
            val c = a.card()
            c.addView(a.label("Nenhum jogo escolhido ainda.", 14f, Tema.MUTED))
            view.addView(c, a.params())
        }
        for (pkg in list) view.addView(gameRow(pkg, pkg in opt), a.params(10))
        view.addView(a.ghostButton("＋  Escolher meus jogos") { pickGames() }, a.params(10))
    }

    private fun gameRow(pkg: String, optimized: Boolean): View {
        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = a.shape(Tema.CARD, 18, Tema.CARD_STROKE)
        row.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12))

        val icon = ImageView(a)
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        try {
            icon.setImageDrawable(a.packageManager.getApplicationIcon(pkg))
        } catch (e: Throwable) {
            icon.background = a.shape(Tema.RED_DARK, 12)
        }
        val iconLp = LinearLayout.LayoutParams(a.dp(46), a.dp(46))
        iconLp.rightMargin = a.dp(12)
        row.addView(icon, iconLp)

        val texts = LinearLayout(a)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(a.label(appLabel(pkg), 15f, Tema.TEXT, true))
        texts.addView(
            a.label(
                if (optimized) "Otimizado ✔" else "Padrão", 12f,
                if (optimized) Tema.GREEN else Tema.MUTED
            )
        )
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val b = if (optimized) a.ghostButton("Reverter") { revertGame(pkg) }
        else a.solidButton("Otimizar") { optimizeGame(pkg) }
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
        a.exec(
            "device_config put game_overlay $pkg mode=2,downscaleFactor=0.7; " +
                "cmd game mode performance $pkg; echo 'Performance ligado: $pkg'; " +
                "echo 'Compilando...'; cmd package compile -m speed -f $pkg; " +
                "echo 'Feche e abra o jogo de novo'"
        ) { code ->
            if (code == 0) {
                setOptimized(pkg, true)
                rebuild()
            }
        }
    }

    private fun revertGame(pkg: String) {
        a.exec(
            "cmd game mode standard $pkg; device_config delete game_overlay $pkg; " +
                "cmd package compile --reset $pkg; echo 'Normal: $pkg'; " +
                "echo 'Feche e abra o jogo de novo'"
        ) { code ->
            if (code == 0) {
                setOptimized(pkg, false)
                rebuild()
            }
        }
    }

    private fun gamesCmd(each: (String) -> String, tail: String, after: (() -> Unit)? = null) {
        val g = selected()
        if (g.isEmpty()) {
            a.showLog("Escolha seus jogos primeiro (botão \"Escolher meus jogos\").")
            return
        }
        a.exec(g.joinToString("; ") { each(it) } + "; " + tail) { code ->
            if (code == 0) after?.invoke()
        }
    }

    private fun pickGames() {
        val pm = a.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinct()
            .sortedBy { it.second.lowercase() }
        val saved = selected().toMutableSet()
        val checked = BooleanArray(apps.size) { apps[it].first in saved }
        AlertDialog.Builder(a)
            .setTitle("Quais são seus jogos?")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, w, c ->
                if (c) saved.add(apps[w].first) else saved.remove(apps[w].first)
            }
            .setPositiveButton("Salvar") { _, _ ->
                prefs().edit().putStringSet("games", saved).apply()
                rebuild()
            }
            .show()
    }

    private fun chipRow(vararg chips: View): LinearLayout {
        val r = LinearLayout(a)
        r.orientation = LinearLayout.HORIZONTAL
        for (c in chips) {
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lp.leftMargin = a.dp(3)
            lp.rightMargin = a.dp(3)
            r.addView(c, lp)
        }
        return r
    }

    /** Cartão com as ações que valem para todos os jogos escolhidos. */
    fun allGamesCard(): LinearLayout {
        val all = a.card()
        all.addView(
            chipRow(
                a.chip("Performance 70%") {
                    gamesCmd({ p ->
                        "device_config put game_overlay $p mode=2,downscaleFactor=0.7; cmd game mode performance $p; echo 'Performance ligado: $p'"
                    }, "echo 'Feche e abra o jogo de novo'")
                },
                a.chip("Estável 40 FPS") {
                    gamesCmd({ p ->
                        "device_config put game_overlay $p mode=2,downscaleFactor=1.0,fps=40; cmd game mode performance $p; echo 'Estável 40 FPS ligado: $p'"
                    }, "echo 'Feche e abra o jogo de novo'")
                },
                a.chip("Normal") {
                    gamesCmd({ p ->
                        "cmd game mode standard $p; device_config delete game_overlay $p; echo 'Normal: $p'"
                    }, "echo 'Feche e abra o jogo de novo'") { clearOptimized() }
                }
            ),
            a.params()
        )
        all.addView(
            chipRow(
                a.chip("Compilar jogos") {
                    gamesCmd({ p -> "echo 'Compilando $p...'; cmd package compile -m speed -f $p" }, "echo 'Pronto'")
                },
                a.chip("Desfazer compilação") {
                    gamesCmd({ p ->
                        "cmd package compile --reset $p; echo 'Padrão restaurado: $p'"
                    }, "echo 'Pronto'") { clearOptimized() }
                }
            ),
            a.params(6)
        )
        return all
    }
}

// FIM Games.kt
