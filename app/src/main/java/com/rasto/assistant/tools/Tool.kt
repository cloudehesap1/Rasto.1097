package com.rasto.assistant.tools

import android.content.Context
import com.rasto.assistant.AppContainer
import com.rasto.assistant.core.ActivityLauncher

enum class ParamType { STRING, INT, NUMBER, BOOL }

data class Param(
    val name: String,
    val type: ParamType,
    val description: String,
    val required: Boolean = false,
    val enumValues: List<String>? = null,
)

data class Source(val title: String, val url: String)

/** Kullanıcıya soru sorulması gerektiğinde (ör. iki "Ahmet" varsa). */
data class Clarification(val question: String, val argName: String, val options: List<String>)

/** Bütün araçların standart dönüşü. [speech] kullanıcıya söylenecek gerçek sonuçtur; sahte başarı yazılmaz. */
data class ToolResult(
    val ok: Boolean,
    val speech: String,
    /** Yapay zekâya geri verilecek ham bilgi (bilgi araçları için) */
    val data: String? = null,
    val sources: List<Source> = emptyList(),
    val clarification: Clarification? = null,
    /** true ise sonuç yapay zekâ tarafından özetlenmeye uygundur (araştırma, hava vb.) */
    val informational: Boolean = false,
    /** Uygulama açıldı ama son adımı (gönder tuşu) kullanıcı yapmalı; ardışık işlemler bunu beklemeli */
    val needsUserTap: Boolean = false,
) {
    companion object {
        fun ok(speech: String, data: String? = null, info: Boolean = false, sources: List<Source> = emptyList()) =
            ToolResult(true, speech, data ?: speech, sources, informational = info)
        fun fail(speech: String) = ToolResult(false, speech)
        fun ask(question: String, arg: String, options: List<String>) =
            ToolResult(false, question, clarification = Clarification(question, arg, options))
    }
}

/** Tip kontrollü, doğrulanmış parametreler. */
class ToolArgs(val values: Map<String, Any?>) {
    fun str(n: String): String? = (values[n] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    fun int(n: String): Int? = values[n] as? Int
    fun num(n: String): Double? = values[n] as? Double
    fun bool(n: String): Boolean = values[n] as? Boolean ?: false
    fun with(n: String, v: Any?) = ToolArgs(values + (n to v))
    val confirmed: Boolean get() = values["_confirmed"] == true
}

class ToolContext(
    val app: Context,
    val c: AppContainer,
    /** Kullanıcının bir önceki cümlesi ("bunu hatırla" için) */
    val previousUserText: String?,
)

abstract class Tool {
    abstract val name: String
    abstract val description: String
    open val params: List<Param> = emptyList()

    /** Onay gerektiren riskli işlemler (mesaj gönderme, silme…) */
    open fun needsConfirmation(args: ToolArgs): Boolean = false
    open fun confirmationPrompt(args: ToolArgs): String = "Bunu yapayım mı?"

    abstract suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult

    /** Yapay zekâ istemi için kısa şema satırı. */
    fun schemaLine(): String {
        val ps = params.joinToString(", ") { p ->
            val t = p.enumValues?.joinToString("|") ?: p.type.name.lowercase()
            "${p.name}${if (p.required) "" else "?"}: $t"
        }
        return "- $name($ps): $description"
    }
}

/** Ekran açan araçlar için dürüst sonuç: açılmadıysa "açtım" denmez. */
fun launchedResult(o: ActivityLauncher.Outcome, text: String): ToolResult = when (o) {
    ActivityLauncher.Outcome.OPENED, ActivityLauncher.Outcome.OPENED_LOCKED,
    ActivityLauncher.Outcome.UNVERIFIED -> ToolResult.ok(text + ActivityLauncher.suffix(o))
    ActivityLauncher.Outcome.NOTIFIED -> ToolResult(true, "Ekranı açma izni olmadığı için bildirim gönderdim, dokunarak açabilirsin.")
    ActivityLauncher.Outcome.BLOCKED -> ToolResult(false, "Telefon, ROZA'nın arka planda ekran açmasını engelledi; bildirime dokunarak açabilirsin. Kalıcı çözüm için Ayarlar > Tanılama'daki adımı uygula.")
    ActivityLauncher.Outcome.NOT_FOUND -> ToolResult.fail("Bunu açabilecek bir uygulama bulamadım.")
    ActivityLauncher.Outcome.FAILED -> ToolResult.fail("Açılamadı.")
}
