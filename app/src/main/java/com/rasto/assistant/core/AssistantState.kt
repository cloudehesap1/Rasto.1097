package com.rasto.assistant.core

/** Sesli asistanın durum makinesi. */
enum class AssistantState(val label: String) {
    DISABLED("Kapalı"),
    STARTING("Başlıyor"),
    STANDBY("Hazır"),
    WAKE_WORD_DETECTED("Uyandı"),
    LISTENING("Dinliyor"),
    PROCESSING("Düşünüyor"),
    SPEAKING("Konuşuyor"),
    WAITING_FOR_FOLLOW_UP("Cevabını bekliyor"),
    ERROR("Hata"),
    STOPPING("Duruyor");

    val isActive: Boolean get() = this != DISABLED && this != STOPPING
}

data class AssistantStatus(
    val state: AssistantState = AssistantState.DISABLED,
    /** Kullanıcıya gösterilecek ek açıklama: "Araştırıyor", hata nedeni vb. */
    val detail: String = "",
    val lastHeard: String = "",
    val lastReply: String = "",
    /** Wake word modeli yüklenmiş ve uyandırma aktif mi */
    val wakeReady: Boolean = false,
    /** Telefon görüşmesi nedeniyle mikrofon bırakıldı mı */
    val pausedForCall: Boolean = false,
)
