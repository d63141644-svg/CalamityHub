package com.calamity.hub

import android.app.Notification
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Percebe mensagens do WhatsApp e chama a Tyna para avisar e ler. */
class TynaListener : NotificationListenerService() {
    private var talker: TynaTalker? = null
    private val lastText = HashMap<String, String>()
    private var lastAt = 0L
    private val ignore = setOf("com.android.systemui", "android")

    override fun onCreate() {
        super.onCreate()
        talker = TynaTalker(this)
    }

    override fun onDestroy() {
        talker?.shutdown()
        talker = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val s = sbn ?: return
        if (s.packageName != "com.whatsapp") return
        val p = getSharedPreferences("hub", MODE_PRIVATE)
        if (!p.getBoolean("tyna_on", false)) return

        val n = s.notification ?: return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        val cat = n.category
        if (cat != null && cat != Notification.CATEGORY_MESSAGE) return

        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
        if (title.isBlank() || text.isBlank()) return
        if (title.equals("WhatsApp", ignoreCase = true)) return

        // não repete a mesma notificação
        if (lastText[s.key] == text) return
        lastText[s.key] = text
        if (lastText.size > 50) lastText.clear()

        val now = System.currentTimeMillis()
        if (now - lastAt < 4000L) return

        // calada durante os jogos
        val games = p.getStringSet("games", emptySet()) ?: emptySet()
        if (p.getBoolean("tyna_quiet", true) && inGame(games)) return

        lastAt = now
        talker?.askAndRead(title, text)
    }

    private fun inGame(games: Set<String>): Boolean {
        if (games.isEmpty()) return false
        return try {
            val usm = getSystemService(UsageStatsManager::class.java)
            val now = System.currentTimeMillis()
            val ev = usm.queryEvents(now - 6 * 3600_000L, now)
            val e = UsageEvents.Event()
            var cur = ""
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                val pkg = e.packageName ?: ""
                if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND &&
                    pkg !in ignore && !pkg.contains("inputmethod")
                ) cur = pkg
            }
            cur in games
        } catch (t: Throwable) {
            false
        }
    }
}
