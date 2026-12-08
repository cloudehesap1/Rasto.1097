package com.rasto.assistant.ai.llm

/** Yapay zekâ arayüzü. ROZA'da tek yapay zekâ telefonda çalışan Gemma 4 E2B'dir (bulut ve API anahtarı yok). */
interface LlmClient {
    val label: String
    /** Telefonda çalışan model mi? (daha sıkı denetlenir) */
    val onDevice: Boolean get() = false
    /** messages: (role "user"|"assistant", metin) */
    suspend fun complete(system: String, messages: List<Pair<String, String>>, json: Boolean = false): String
}
