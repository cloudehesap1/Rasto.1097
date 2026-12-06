package com.rasto.assistant.whatsapp

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.service.RastoNotificationListener

/**
 * WhatsApp bildirimlerinden gelen mesajlar. Yalnızca bellekte tutulur (en fazla 60 mesaj),
 * diske yazılmaz; uygulama kapanınca silinir. WhatsApp veritabanına erişilmez.
 */
object WhatsAppStore {
    val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    data class Message(val sender: String, val text: String, val group: String?, val time: Long, val key: String)
    data class ReplyTarget(val title: String, val key: String, val action: PendingIntent, val inputs: Array<RemoteInput>)

    private val messages = ArrayDeque<Message>()
    private val replyTargets = LinkedHashMap<String, ReplyTarget>()
    private val lock = Any()

    /** Yeni mesaj geldiğinde (sesli duyuru için) çağrılır. */
    @Volatile var onNewMessage: ((Message) -> Unit)? = null

    fun listenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(context, RastoNotificationListener::class.java).flattenToString()
        return flat.split(':').any { it == me || it.startsWith(context.packageName + "/") }
    }

    fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName !in PACKAGES) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras ?: return
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        var sender = title
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        // MessagingStyle: en son mesajı ve gerçek göndereni al
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val last = style?.messages?.lastOrNull()
        if (last != null) {
            text = last.text?.toString() ?: text
            last.person?.name?.toString()?.let { sender = it }
        } else if (isGroup && title.contains(":")) {
            sender = title.substringAfter(":").trim()
        }
        if (text.isBlank() || Regex("^\\d+ (yeni )?mesaj").containsMatchIn(text) || text.contains("new messages")) return
        val group = if (isGroup) (convTitle ?: title.substringBefore(":")).replace(Regex("\\s*\\(\\d+ mesaj\\)"), "").trim() else null
        val chatTitle = group ?: sender
        val msg = Message(sender, text, group, sbn.postTime, sbn.key)

        // Yanıt eylemi (RemoteInput) – resmî bildirim yanıtı
        val actions: List<Notification.Action> = n.actions?.toList() ?: emptyList()
        val reply = actions.firstOrNull { a -> a.remoteInputs?.isNotEmpty() == true && a.actionIntent != null }

        synchronized(lock) {
            if (messages.none { it.key == msg.key && it.text == msg.text }) {
                messages.addFirst(msg)
                while (messages.size > 60) messages.removeLast()
            } else return
            if (reply != null) {
                replyTargets.remove(chatTitle)
                replyTargets[chatTitle] = ReplyTarget(chatTitle, sbn.key, reply.actionIntent, reply.remoteInputs)
                while (replyTargets.size > 30) replyTargets.remove(replyTargets.keys.first())
            }
        }
        onNewMessage?.invoke(msg)
    }

    fun removed(sbn: StatusBarNotification) {
        if (sbn.packageName !in PACKAGES) return
        synchronized(lock) {
            val it = replyTargets.entries.iterator()
            while (it.hasNext()) if (it.next().value.key == sbn.key) it.remove()
        }
    }

    private fun matches(name: String, query: String): Boolean {
        val n = TurkishText.asciiFold(TurkishText.normalize(name))
        return TurkishText.stemCandidates(TurkishText.normalize(query).replace("'", "' ").substringBefore("'").ifBlank { query })
            .plus(TurkishText.stemCandidates(query))
            .map { TurkishText.asciiFold(it.replace("'", "")) }
            .any { q -> q.length >= 2 && (n == q || n.split(' ').contains(q) || n.startsWith(q) || (q.length >= 4 && n.contains(q))) }
    }

    fun recent(sender: String?, count: Int): List<Message> = synchronized(lock) {
        messages.filter { sender == null || matches(it.sender, sender) || (it.group != null && matches(it.group, sender)) }.take(count)
    }

    fun all(): List<Message> = synchronized(lock) { messages.toList() }

    fun findReplyTarget(who: String): ReplyTarget? = synchronized(lock) {
        replyTargets.values.lastOrNull { matches(it.title, who) }
    }

    fun sendReply(context: Context, t: ReplyTarget, text: String): Boolean = try {
        val intent = Intent()
        val bundle = Bundle()
        for (ri in t.inputs) bundle.putCharSequence(ri.resultKey, text)
        RemoteInput.addResultsToIntent(t.inputs, intent, bundle)
        t.action.send(context, 0, intent)
        true
    } catch (e: Exception) {
        false
    }

    fun clear() = synchronized(lock) { messages.clear(); replyTargets.clear() }
}
