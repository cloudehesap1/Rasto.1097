package com.rasto.assistant.ai.model

/** Yapay zekânın ya da yerel niyet motorunun çağırmak istediği tek bir araç. */
data class ToolCall(val tool: String, val args: Map<String, Any?> = emptyMap()) {
    override fun toString(): String = "$tool${args.filterValues { it != null }}"
}
