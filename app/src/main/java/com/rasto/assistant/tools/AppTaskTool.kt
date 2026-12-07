package com.rasto.assistant.tools

import com.rasto.assistant.control.AppGoal
import com.rasto.assistant.control.UniversalAppControlEngine

/**
 * Herhangi bir uygulamada doğal dilde verilen görev: "Netflix'te X'in 3. sezon 5. bölümünü aç",
 * "Trendyol'da kablosuz kulaklık ara", "Chrome'da site.com'a gir". Uygulamaya özel sabit adım yoktur;
 * UniversalAppControlEngine ekranı okuyup adım adım ilerler ve sonucu doğrular.
 * Hassas bir düğmeye gelirse durur, onay ister (_approve).
 */
class AppTaskTool : Tool() {
    override val name = "app_task"
    override val description = "Telefondaki herhangi bir uygulamada görev yapar: içerik arama/açma/oynatma, sezon-bölüm seçme, ürün arama, web sitesi açma (ekranı okuyarak)"
    override val params = listOf(
        Param("app", ParamType.STRING, "uygulama adı", true),
        Param("kind", ParamType.STRING, "tür", false, listOf("open", "play", "search", "show", "url", "free")),
        Param("query", ParamType.STRING, "aranacak/açılacak içerik"),
        Param("season", ParamType.INT, "sezon"),
        Param("episode", ParamType.INT, "bölüm"),
        Param("url", ParamType.STRING, "web adresi"),
        Param("goal", ParamType.STRING, "kullanıcının cümlesi"),
        Param("_approve", ParamType.STRING, "hassas adım onayı"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val engine = UniversalAppControlEngine(ctx.app, ctx.c)
        args.str("_approve")?.let { a ->
            val yes = com.rasto.assistant.core.text.TurkishText.yesNo(a) == true
            val o = engine.resume(yes)
            return if (o.approvalLabel != null) ToolResult.ask(o.speech, "_approve", listOf("evet", "hayır")) else if (o.ok) ToolResult.ok(o.speech) else ToolResult.fail(o.speech)
        }
        val app = args.str("app") ?: return ToolResult.ask("Hangi uygulamada?", "app", emptyList())
        val kind = when (args.str("kind")) {
            "play" -> AppGoal.Kind.PLAY; "search" -> AppGoal.Kind.SEARCH; "show" -> AppGoal.Kind.SHOW; "url" -> AppGoal.Kind.URL; "free" -> AppGoal.Kind.FREE
            "open" -> AppGoal.Kind.OPEN
            else -> if (args.str("query") != null) AppGoal.Kind.PLAY else AppGoal.Kind.OPEN
        }
        // Kullanıcı kararı: ROZA yalnızca dizinin/filmin/kanalın sayfasını açar; sezon ve bölümü kullanıcı seçer
        val askedEpisode = args.int("season") != null || args.int("episode") != null
        val goal = AppGoal(app, kind, args.str("query"), null, null, args.str("url"), args.str("goal") ?: "$app ${args.str("query") ?: ""}")
        val o0 = engine.run(goal)
        val o = if (askedEpisode && o0.ok) o0.copy(speech = o0.speech.replace("Gerisini sen seçebilirsin.", "Sezonu ve bölümü sen seçebilirsin.")) else o0
        return when {
            o.approvalLabel != null -> ToolResult.ask(o.speech, "_approve", listOf("evet", "hayır"))
            o.ok -> ToolResult.ok(o.speech)
            else -> ToolResult.fail(o.speech)
        }
    }
}
