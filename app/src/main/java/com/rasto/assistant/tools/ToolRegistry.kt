package com.rasto.assistant.tools

import com.rasto.assistant.ai.model.ToolCall

/** Araç kaydı + parametre doğrulama. Yapay zekâdan gelen metin hiçbir zaman komut olarak çalıştırılmaz. */
class ToolRegistry(tools: List<Tool>) {
    private val byName = tools.associateBy { it.name }
    val all: List<Tool> get() = byName.values.toList()

    fun get(name: String): Tool? = byName[name]

    sealed class Validation {
        data class Ok(val tool: Tool, val args: ToolArgs) : Validation()
        data class Bad(val message: String) : Validation()
    }

    fun validate(call: ToolCall): Validation {
        val tool = byName[call.tool] ?: return Validation.Bad("Bilinmeyen araç: ${call.tool}")
        val out = HashMap<String, Any?>()
        for (p in tool.params) {
            val raw = call.args[p.name]
            if (raw == null || (raw is String && raw.isBlank())) {
                continue
            }
            val v: Any? = when (p.type) {
                ParamType.STRING -> raw.toString().take(2000)
                ParamType.INT -> when (raw) {
                    is Number -> raw.toInt()
                    is String -> raw.trim().replace(",", ".").toDoubleOrNull()?.toInt()
                    else -> null
                }
                ParamType.NUMBER -> when (raw) {
                    is Number -> raw.toDouble()
                    is String -> raw.trim().replace(",", ".").toDoubleOrNull()
                    else -> null
                }
                ParamType.BOOL -> when (raw) {
                    is Boolean -> raw
                    is String -> raw.equals("true", true) || raw == "1" || raw.equals("evet", true)
                    is Number -> raw.toInt() != 0
                    else -> null
                }
            }
            if (v == null) return Validation.Bad("${p.name} parametresi geçersiz")
            if (p.enumValues != null && v is String && v !in p.enumValues) {
                return Validation.Bad("${p.name} için geçersiz değer: $v")
            }
            out[p.name] = v
        }
        if (call.args["_confirmed"] == true) out["_confirmed"] = true
        return Validation.Ok(tool, ToolArgs(out))
    }

    fun schema(): String = byName.values.joinToString("\n") { it.schemaLine() }
}
