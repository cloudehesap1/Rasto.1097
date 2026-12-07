package com.rasto.assistant.ai

import com.rasto.assistant.tools.FoundFile

/** Kısa süreli konuşma bağlamı: önceki cümleler ve "o", "onu", "ilkini" gibi referanslar için son nesneler. */
class ConversationContext {
    @Volatile var lastContact: String? = null
    @Volatile var lastQuery: String? = null
    @Volatile var lastFiles: List<FoundFile> = emptyList()
    /** WhatsApp cevap taslağı: kişi + (varsa) hazırlanan mesaj. Mesaj boşsa kullanıcının söyleyeceği cümle beklenir. */
    @Volatile var draftContact: String? = null
    @Volatile var draftMessage: String? = null
    private val history = ArrayDeque<Pair<String, String>>()
    private var lastAt = 0L

    @Synchronized fun add(role: String, text: String) {
        if (text.isBlank()) return
        // 15 dakikadan eski bağlam unutulur
        if (System.currentTimeMillis() - lastAt > 15 * 60_000) history.clear()
        lastAt = System.currentTimeMillis()
        history.addLast(role to text.take(1500))
        while (history.size > 14) history.removeFirst()
    }

    @Synchronized fun recent(): List<Pair<String, String>> =
        if (System.currentTimeMillis() - lastAt > 15 * 60_000) emptyList() else history.toList()

    @Synchronized fun clear() { history.clear(); lastContact = null; lastQuery = null; lastFiles = emptyList() }

    fun referenceHints(): String = buildString {
        lastContact?.let { append("Son bahsedilen kişi: $it. ") }
        lastQuery?.let { append("Son aranan içerik: $it. ") }
        if (lastFiles.isNotEmpty()) append("Son dosya listesi: " + lastFiles.mapIndexed { i, f -> "${i + 1}=${f.name}" }.joinToString(", ") + ". ")
    }
}
