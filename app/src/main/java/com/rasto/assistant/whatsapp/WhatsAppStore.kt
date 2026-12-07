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
        val extras = n.extras ?: return
        val isSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        var sender = title
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        // MessagingStyle: en son mesajı ve gerçek göndereni al
        val style = try { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) } catch (_: Exception) { null }
        val last = style?.messages?.lastOrNull()
        if (last != null) {
            text = last.text?.toString() ?: text
            last.person?.name?.toString()?.let { sender = it }
        } else if (isGroup && title.contains(":")) {
            sender = title.substringAfter(":").trim()
        }

        // Toplu (özet) bildirim: "Ali: selam" satırlarını tek tek mesaj olarak al
        if (isSummary || title.equals("WhatsApp", true) || title.equals("WhatsApp Business", true)) {
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            lines?.forEach { line ->
                val l = line.toString()
                val idx = l.indexOf(": ")
                if (idx > 0) addMessage(Message(l.substring(0, idx).trim(), l.substring(idx + 2).trim(), null, sbn.postTime, sbn.key + "#" + l.hashCode()), notify = false)
            }
            if (style == null || last == null) return
        }
        if (text.isBlank() || Regex("^\\d+ (yeni )?mesaj").containsMatchIn(text) || text.contains("sohbetten") ||
            text.contains("new messages") || text.contains("messages from")) return
        val group = if (isGroup) (convTitle ?: title.substringBefore(":")).replace(Regex("\\s*\\(\\d+ mesaj\\)"), "").trim() else null
        val chatTitle = group ?: sender
        val msg = Message(sender, text, group, sbn.postTime, sbn.key)

        // Yanıt eylemi (RemoteInput) – resmî bildirim yanıtı
        val actions: List<Notification.Action> = n.actions?.toList() ?: emptyList()
        val reply = actions.firstOrNull { a -> a.remoteInputs?.isNotEmpty() == true && a.actionIntent != null }

        val added = addMessage(msg, notify = true)
        if (reply != null) synchronized(lock) {
            replyTargets.remove(chatTitle)
            replyTargets[chatTitle] = ReplyTarget(chatTitle, sbn.key, reply.actionIntent, reply.remoteInputs)
            while (replyTargets.size > 30) replyTargets.remove(replyTargets.keys.first())
        }
        if (!added) return
    }

    private fun addMessage(msg: Message, notify: Boolean): Boolean {
        synchronized(lock) {
            if (messages.any { it.sender == msg.sender && it.text == msg.text }) return false
            messages.addFirst(msg)
            while (messages.size > 60) messages.removeLast()
        }
        if (notify) onNewMessage?.invoke(msg)
        return true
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
        messages.filter { sender == null || matches(it.sender, sender) || (it.group != null && matches(it.group, sender)) }.sortedByDescending { it.time }.take(count)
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
