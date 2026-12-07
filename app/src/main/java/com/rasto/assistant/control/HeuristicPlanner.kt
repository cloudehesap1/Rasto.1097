package com.rasto.assistant.control

/**
 * AppTaskPlanner'ın kural tabanlı çekirdeği: uygulamadan bağımsız, ekran öğelerinin ANLAMINA göre karar verir
 * (arama kutusu, arama düğmesi, sonuç listesi, sezon/bölüm seçici, oynat düğmesi).
 * Netflix, BluTV, Spotify, Trendyol… için ayrı sabit adımlar YOKTUR; her ekran yeniden incelenir.
 * Karar veremediğinde null döner → Gemma 4 E2B planlayıcısı devreye girer.
 * Saf Kotlin: JVM'de test edilir.
 */
class HeuristicPlanner(val goal: AppGoal, private val learnedSearchLabel: String? = null) {

    enum class Phase { START, FIND_SEARCH, TYPE, SUBMIT, PICK_RESULT, SEASON, EPISODE, PLAY, VERIFY, DONE }

    var phase = Phase.START
        private set
    private val failed = HashSet<String>()   // işe yaramayan öğeler (etiket ya da yazısız simgede konum)
    /** Yazısız simge deneniyor (arama olabilir): sonraki ekranda yazı kutusu çıkmazsa geri dönülür */
    private var probing: String? = null
    fun keyOf(e: UiElement) = stable(e).ifBlank { "@${e.left / 20}x${e.top / 20}" }
    /** Süre gibi sürekli değişen kısımlar atılmış etiket ("Prens 1 sezon bolum 1 00:05 / 38:07" → saat yok) */
    fun stable(e: UiElement) = e.norm.replace(TIME, " ").replace(Regex("\\s+"), " ").trim()
    private val TIME = Regex("\\d{1,2}\\s?:\\s?\\d{2}(\\s?:\\s?\\d{2})?")
    /** Oynatıcı/mini oynatıcı ya da "izlemeye devam" kartı: üzerinde süre yazar */
    private fun playerish(e: UiElement) = TIME.containsMatchIn("${e.text} ${e.desc}")
    fun isFailed(e: UiElement) = keyOf(e) in failed
    private var scrolls = 0
    private var waits = 0
    private var resultClicks = 0
    /** Sezon değişti: bölüm listesi yenilenene kadar bir kez bekle */
    private var seasonJustPicked = false
    private var listScrolls = 0

    /** Öğeleri içeren en küçük kaydırılabilir alan; yoksa öğelerin kapladığı alan */
    fun listRegion(s: ScreenSnapshot, items: List<UiElement>): List<Int> {
        val first = items.first()
        val cx = (first.left + first.right) / 2; val cy = (first.top + first.bottom) / 2
        s.elements.filter { it.scrollable && it.left <= cx && cx <= it.right && it.top <= cy && cy <= it.bottom }
            .minByOrNull { it.area }?.let { return listOf(it.left, it.top, it.right, it.bottom) }
        return listOf(items.minOf { it.left }, items.minOf { it.top }, items.maxOf { it.right }, items.maxOf { it.bottom })
    }
    /** Arama yolu için kullanılan etiket (başarıda öğrenilir) */
    var usedSearchLabel: String? = null
        private set

    fun markNoEffect(e: UiElement) { failed += keyOf(e) }
    /** Denenen simge başka bir pencere açtı ve yürütücü zaten geri döndü: simgeyi işaretle, ayrıca geri basma */
    fun cancelProbe() { probing?.let { failed += it }; probing = null }

    private val SEARCH = Regex("(^|[^a-z])(ara|arama|search|bul|kesfet|explore|find)([^a-z]|$)")
    private val SEASON = Regex("(?:^|[^a-z])(?:sezon|season|s)\\s*(\\d{1,2})(?:[^0-9]|$)|(?:^|[^0-9.])(\\d{1,2})\\s*\\.?\\s*(?:sezon|season|s)(?:[^a-z]|$)")
    private val PLAYRX = Regex("(^|[^a-z])(oynat|izle|play|baslat|devam et|izlemeye devam|resume|watch|dinle|karisik cal|shuffle|cal)([^a-z]|$)")
    private val PAUSERX = Regex("(^|[^a-z])(duraklat|pause|durdur)([^a-z]|$)")
    private val LOGIN = Regex("(giris yap|oturum ac|sign in|log in|login|uye girisi)")

    /** Kavram → arayüzde sık görülen etiketler ("en popüler" → "Popüler", "Top 10", "Trend") */
    private val CONCEPTS = listOf(
        Regex("(popüler|populer|trend|gündem|gundem|en çok izlenen|en cok izlenen)") to listOf("popüler", "populer", "trend", "top 10", "gündem", "en çok izlenen", "en cok izlenen", "popular", "trending"),
        Regex("(son dinlediğim|son dinledigim|en son dinlediğim|en son dinledigim|son çalınan|son calinan|son çaldığım)") to listOf("son çalınanlar", "son calinanlar", "yakınlarda çalınanlar", "yakinlarda calinanlar", "son dinlenenler", "recently played", "recents"),
        Regex("(beğendiğim|begendigim|favori)") to listOf("beğenilen şarkılar", "begenilen sarkilar", "liked songs", "favoriler", "favorites", "beğendiklerim"),
        Regex("(listem|izleme listem|kaydettiğim|kaydettigim)") to listOf("listem", "my list", "izleme listesi", "watchlist", "kaydedilenler", "saved"),
        Regex("(dün izlediğim|dun izledigim|izlediğim|izledigim|izleme geçmiş|izleme gecmis)") to listOf("izleme geçmişi", "izleme gecmisi", "watch history", "geçmiş", "gecmis", "history"),
        Regex("(yeni çıkan|yeni cikan|yeniler|yeni eklenen)") to listOf("yeni", "new", "yeni ve popüler", "new & hot", "yeni eklenenler"),
    )

    fun conceptLabels(): List<String>? {
        val q = goal.query ?: return null
        return CONCEPTS.firstOrNull { it.first.containsMatchIn(q.lowercase()) }?.second
    }

    private fun usable(e: UiElement) = keyOf(e) !in failed
    private val NOT_SEARCH_ICON = Regex("(paylas|share|menu|menü|geri|back|bildirim|notification|profil|profile|ayar|setting|kapat|close|cast|yayınla|more|daha fazla)")

    /** Üst çubuktaki yazısız simgeler (arama büyüteci çoğu zaman böyledir), sağdan sola */
    private fun unlabeledTopIcons(s: ScreenSnapshot): List<UiElement> = s.elements
        .filter { it.clickable && !it.editable && usable(it) && it.top < s.screenHeight * 0.16 && (it.right - it.left) < 260 }
        .filter { it.text.isBlank() && it.desc.isBlank() && !NOT_SEARCH_ICON.containsMatchIn(it.viewId.lowercase()) }
        .sortedByDescending { it.right }

    private fun searchField(s: ScreenSnapshot): UiElement? {
        val edits = s.elements.filter { it.editable && usable(it) }
        return edits.firstOrNull { SEARCH.containsMatchIn(it.norm) || it.viewId.contains("search", true) } ?: edits.singleOrNull()
    }

    private fun searchButton(s: ScreenSnapshot): UiElement? {
        learnedSearchLabel?.let { l -> s.elements.firstOrNull { it.clickable && usable(it) && it.norm == l }?.let { return it } }
        val cands = s.elements.filter { (it.clickable || it.role == UiElement.Role.TAB) && usable(it) && !it.editable }
        return cands.firstOrNull { it.viewId.contains("search", true) }
            ?: cands.firstOrNull { SEARCH.containsMatchIn(it.norm) && it.norm.length <= 30 }
    }

    /** Arama sonuçlarından sorguya en çok benzeyen tıklanabilir öğe (arama kutusu ve öneri satırı hariç) */
    private fun bestResult(s: ScreenSnapshot, q: String): UiElement? {
        val field = searchField(s)
        val qn = UiText.norm(q)
        return s.elements.asSequence()
            .filter { it.clickable && !it.editable && usable(it) && it.id != field?.id }
            .filter { field == null || it.top >= field.bottom - 4 }
            .filter { !SEARCH.containsMatchIn(it.norm) || UiText.match(q, it.label) >= 0.99 }
            .filter { !playerish(it) }
            .map { e -> e to UiText.match(q, e.label) + (if (e.norm == qn) 0.3 else 0.0) + (if (e.area > 40_000) 0.05 else 0.0) -
                (if ((goal.season != null || goal.episode != null) && Regex("(bolum|episode|sezon|season)").containsMatchIn(e.norm)) 0.4 else 0.0) }
            .filter { it.second >= 0.5 }
            .maxByOrNull { it.second }?.first
    }

    private fun seasonOf(e: UiElement): Int? {
        val m = SEASON.find(e.norm) ?: return null
        return (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull()
    }

    private fun episodeMatch(e: UiElement, n: Int): Boolean {
        val t = e.norm
        return Regex("(^|[^0-9])$n\\s*\\.?\\s*bolum|bolum\\s*$n([^0-9]|$)|episode\\s*$n([^0-9]|$)|(^|\\s)e\\s?$n([^0-9]|$)|^$n\\s*\\.?\\s+\\S|^$n$|(^|[^0-9])b\\s?$n([^0-9]|$)").containsMatchIn(t)
    }

    private fun playButton(s: ScreenSnapshot) = s.elements.firstOrNull { it.clickable && usable(it) && PLAYRX.containsMatchIn(it.norm) && it.norm.length <= 40 }
    fun looksPlaying(s: ScreenSnapshot) = s.elements.any { PAUSERX.containsMatchIn(it.norm) && it.norm.length <= 30 }

    /** Giriş ekranı mı (arama yok, giriş düğmesi/şifre alanı var)? */
    fun needsLogin(s: ScreenSnapshot) = s.elements.any { it.password } ||
        (s.elements.any { it.clickable && LOGIN.containsMatchIn(it.norm) } && searchButton(s) == null && searchField(s) == null && s.elements.count { it.clickable } < 12)

    /**
     * Bir sonraki işlem. null → kurallar karar veremedi (Gemma'ya sor).
     */
    private val PROFILE = Regex("(kim izliyor|who.?s watching|profil sec|profilini sec|choose profile|select profile|kim izleyecek)")
    private val SKIP_AD = Regex("^(reklami gec|reklamı geç|skip ad|skip ads|skip|atla|gec|reklami atla|kapat x|close ad)$")
    private var profilePicked = false

    /** Gemma'ya ve kullanıcıya: başlık sayfası açıldı mı (sorgu ekranda başlık olarak görünüyor mu) */
    fun titleVisible(s: ScreenSnapshot): Boolean {
        val q = goal.query ?: return false
        return s.elements.any { !it.editable && (it.norm == UiText.norm(q) || UiText.match(q, it.label) >= 0.99 && it.norm.length <= UiText.norm(q).length + 12) }
    }

    fun next(s: ScreenSnapshot): UiAction? {
        if (needsLogin(s)) return UiAction.Fail("Bu uygulamada önce giriş yapman gerekiyor; giriş bilgilerini ben girmem.")
        // Reklam geçme düğmesi
        s.elements.firstOrNull { it.clickable && usable(it) && SKIP_AD.matches(it.norm) }?.let { return UiAction.Click(it.id, "reklamı geç") }
        // Netflix vb. "Kim izliyor?" profil seçimi: ilk profil (çocuk profili ve düzenle/ekle hariç)
        if (!profilePicked && s.elements.any { PROFILE.containsMatchIn(it.norm) }) {
            s.elements.filter { it.clickable && usable(it) && it.norm.isNotBlank() && !PROFILE.containsMatchIn(it.norm) &&
                !Regex("(duzenle|edit|ekle|add|cocuk|kids|yonet|manage)").containsMatchIn(it.norm) }
                .minByOrNull { it.top * 10 + it.left / 100 }
                ?.let { profilePicked = true; return UiAction.Click(it.id, "profil: ${it.label}") }
        }
        when (phase) {
            Phase.START -> {
                // Kavram isteği ("en popüler diziler", "son dinlediğim albüm"): önce ekranda o bölümü ara
                conceptLabels()?.let { labels ->
                    s.elements.firstOrNull { e -> e.clickable && usable(e) && labels.any { l -> e.norm == UiText.norm(l) || e.norm.startsWith(UiText.norm(l)) } }
                        ?.let { e -> phase = if (goal.kind == AppGoal.Kind.PLAY) Phase.PICK_RESULT else Phase.DONE; return UiAction.Click(e.id, "bölüm: ${e.label}") }
                    if (scrolls < 3) { scrolls++; return UiAction.Scroll(true) }
                    return null
                }
                if (goal.query.isNullOrBlank()) { phase = Phase.DONE; return UiAction.Done("açıldı") }
                phase = Phase.FIND_SEARCH
                return next(s)
            }
            Phase.FIND_SEARCH -> {
                searchField(s)?.let { probing = null; phase = Phase.TYPE; return next(s) }
                // Denenen simge arama değilmiş: işaretle, geri dön
                probing?.let { k -> failed += k; probing = null; return UiAction.Back }
                searchButton(s)?.let { usedSearchLabel = it.norm; return UiAction.Click(it.id, "arama") }
                unlabeledTopIcons(s).firstOrNull()?.let { probing = keyOf(it); return UiAction.Click(it.id, "arama simgesi olabilir") }
                if (waits < 2) { waits++; return UiAction.Wait(1200) }
                return null
            }
            Phase.TYPE -> {
                val f = searchField(s) ?: run { phase = Phase.FIND_SEARCH; return next(s) }
                phase = Phase.SUBMIT
                return UiAction.Type(f.id, goal.query!!)
            }
            Phase.SUBMIT -> {
                phase = Phase.PICK_RESULT; waits = 0
                val f = searchField(s)
                // Öneri listesinde birebir eşleşen satır varsa ona dokun; yoksa klavyeden "ara"
                bestResult(s, goal.query!!)?.takeIf { UiText.match(goal.query, it.label) >= 0.99 && f != null && it.top < s.screenHeight / 2 }
                    ?.let { if (goal.kind == AppGoal.Kind.SEARCH) phase = Phase.PICK_RESULT; return UiAction.Click(it.id, "öneri") }
                return if (f != null) UiAction.Submit(f.id) else UiAction.Wait(1000)
            }
            Phase.PICK_RESULT -> {
                if (goal.kind == AppGoal.Kind.SEARCH) { phase = Phase.DONE; return UiAction.Done("\"${goal.query}\" için sonuçlar açıldı") }
                val q = goal.query ?: ""
                val r = if (q.isNotBlank()) bestResult(s, q) else null
                // Tam eşleşme yoksa sonuçların yüklenmesi için bir kez bekle
                if (r != null && r.norm != UiText.norm(q) && waits == 0) { waits++; return UiAction.Wait(1500) }
                if (r != null && resultClicks < 3) {
                    resultClicks++
                    phase = when {
                        goal.season != null -> Phase.SEASON
                        goal.episode != null -> Phase.EPISODE
                        else -> Phase.DONE   // yalnızca dizinin/filmin/kanalın sayfası açılır; gerisini kullanıcı seçer
                    }
                    scrolls = 0
                    return UiAction.Click(r.id, "sonuç: ${r.label}")
                }
                if (waits < 3) { waits++; return UiAction.Wait(1500) }
                if (scrolls < 2) { scrolls++; return UiAction.Scroll(true) }
                return null
            }
            Phase.SEASON -> {
                val want = goal.season!!
                // Oynatıcı kartları ("Prens - 1. Sezon Bölüm 1 00:05 / 38:07") ve bölüm satırları sezon seçici değildir
                val seasons = s.elements.filter { (it.clickable || it.role == UiElement.Role.TAB) && seasonOf(it) != null && !playerish(it) &&
                    !Regex("(bolum|episode)").containsMatchIn(it.norm) && !Regex("\\d[.,]\\d").containsMatchIn(it.text) && usable(it) }
                val exact = seasons.firstOrNull { seasonOf(it) == want }
                val selector = seasons.firstOrNull { Regex("(sec|select|sezonlar|seasons)").containsMatchIn(it.norm) }
                // Açık sezon listesi: seçici dışındaki sezon satırları
                val items = seasons.filter { it.id != selector?.id }
                val exactItem = items.firstOrNull { seasonOf(it) == want }
                if (exactItem != null && items.size >= 2) { phase = Phase.EPISODE; scrolls = 0; seasonJustPicked = true; return UiAction.Click(exactItem.id, "sezon $want") }
                if (items.size >= 2 && exactItem == null) {
                    // İstenen sezon listede görünmüyor: yalnızca listeyi, küçük adımlarla, doğru yöne kaydır
                    val nums = items.mapNotNull { seasonOf(it) }
                    val forward = want > (nums.maxOrNull() ?: 0)
                    if (listScrolls < 12) { listScrolls++; return UiAction.Scroll(forward, listRegion(s, items)) }
                    return null
                }
                when {
                    exact == null && selector != null -> return UiAction.Click(selector.id, "sezon seçici")
                    seasons.size == 1 && exact != null && (exact.selected || !exact.clickable) -> { phase = Phase.EPISODE; scrolls = 0; return next(s) }
                    seasons.size >= 2 && exact != null -> { phase = Phase.EPISODE; scrolls = 0; seasonJustPicked = true; return UiAction.Click(exact.id, "sezon $want") }
                    seasons.size == 1 && exact != null -> { // tek görünen sezon istenen: zaten seçili say, ama listeyse aç
                        phase = Phase.EPISODE; scrolls = 0; return next(s)
                    }
                    seasons.size == 1 -> return UiAction.Click(seasons[0].id, "sezon seçici") // açılır liste: diğer sezonlar görünecek
                }
                if (scrolls < 8) { scrolls++; return UiAction.Scroll(true) }
                if (want == 1) { phase = Phase.EPISODE; scrolls = 0; return next(s) }
                return null
            }
            Phase.EPISODE -> {
                if (seasonJustPicked) { seasonJustPicked = false; return UiAction.Wait(1800) }
                val want = goal.episode ?: run { phase = Phase.PLAY; return next(s) }
                // Başka sezona ait satırlar ve oynatıcı kartları atlanır
                fun okSeason(e: UiElement): Boolean {
                    // Sezon seçicinin kendisi ("2.Sezon · Sezon Seçin") bölüm değildir
                    if (seasonOf(e) != null && !Regex("(bolum|episode)").containsMatchIn(e.norm)) return false
                    return goal.season == null || seasonOf(e)?.let { it == goal.season } ?: true
                }
                s.elements.firstOrNull { it.clickable && usable(it) && !playerish(it) && okSeason(it) && episodeMatch(it, want) }
                    ?.let { phase = Phase.VERIFY; waits = 0; return UiAction.Click(it.id, "bölüm $want") }
                // Bölüm metni tıklanamaz bir satırdaysa en yakın tıklanabilir üst öğe yürütücüde bulunur
                s.elements.firstOrNull { usable(it) && !playerish(it) && okSeason(it) && episodeMatch(it, want) }
                    ?.let { phase = Phase.VERIFY; waits = 0; return UiAction.Click(it.id, "bölüm $want") }
                if (scrolls < 16) { scrolls++; return UiAction.Scroll(true) }
                return UiAction.Fail("${goal.season?.let { "$it. sezonda " } ?: ""}$want. bölümü listede bulamadım.")
            }
            Phase.PLAY -> {
                if (looksPlaying(s)) { phase = Phase.DONE; return UiAction.Done("oynatılıyor") }
                playButton(s)?.let { phase = Phase.VERIFY; waits = 0; return UiAction.Click(it.id, "oynat") }
                phase = Phase.VERIFY; waits = 0
                return UiAction.Wait(1500)
            }
            Phase.VERIFY -> {
                if (looksPlaying(s)) { phase = Phase.DONE; return UiAction.Done("oynatılıyor") }
                // Bölüm/oynat ekranı açıldıysa ve "Oynat" düğmesi duruyorsa bas
                playButton(s)?.takeIf { waits == 0 }?.let { waits++; return UiAction.Click(it.id, "oynat") }
                if (waits < 4) { waits++; return UiAction.Wait(1500) }
                phase = Phase.DONE
                return UiAction.Done("oynatma başlatıldı ama ekranda doğrulayamadım")
            }
            Phase.DONE -> return UiAction.Done("tamam")
        }
    }

    /** Sezon yeni seçildi, liste yenileniyor: Gemma'ya sormadan önce beklenmeli */
    fun waitingForList() = seasonJustPicked

    /** Kararın (hangi sonuç / sezon / bölüm) Gemma'ya bırakıldığı aşamalar */
    fun isChoicePhase() = phase in setOf(Phase.PICK_RESULT, Phase.SEASON, Phase.EPISODE) && !(phase == Phase.PICK_RESULT && goal.kind == AppGoal.Kind.SEARCH)

    /** Gemma'ya o anki alt hedef */
    fun phaseHint(): String = when (phase) {
        Phase.PICK_RESULT -> "Arama sonuçlarından \"${goal.query}\" içeriğinin KENDİSİNE dokun (oyuncu, bölüm, reklam ya da oynatıcı kartı değil)." +
            if (goal.season == null && goal.episode == null && goal.kind == AppGoal.Kind.PLAY) " Açıldıktan sonra oynat." else ""
        Phase.SEASON -> "Şimdi ${goal.season}. sezonu seçmelisin. Sezon listesi açıksa ${goal.season}. sezona dokun (\"${goal.season}.S\", \"S${goal.season}\", \"Sezon ${goal.season}\" gibi yazılabilir; dublaj/altyazı seçenekleri varsa herhangi biri olur). " +
            "Liste kapalıysa sezon seçiciye (\"Sezon Seçin\" gibi) dokun. Görünmüyorsa aşağı kaydır."
        Phase.EPISODE -> "Şimdi ${goal.season?.let { "$it. sezonun " } ?: ""}${goal.episode}. bölümüne dokun (\"Bölüm ${goal.episode}\", \"${goal.episode}. Bölüm\", \"E${goal.episode}\" gibi). Görünmüyorsa aşağı kaydır."
        else -> ""
    }

    /** Gemma bir öğeye dokunduysa aşamayı ilerlet */
    fun afterLlmClick(e: UiElement) {
        when (phase) {
            Phase.PICK_RESULT -> { resultClicks++; scrolls = 0; phase = when {
                goal.season != null -> Phase.SEASON; goal.episode != null -> Phase.EPISODE
                goal.kind == AppGoal.Kind.PLAY -> Phase.PLAY; else -> Phase.DONE } }
            Phase.SEASON -> if (seasonOf(e) == goal.season || Regex("(^|[^0-9])${goal.season}([^0-9]|$)").containsMatchIn(e.norm) && !Regex("(sec|select)").containsMatchIn(e.norm)) {
                phase = Phase.EPISODE; scrolls = 0; seasonJustPicked = true }
            Phase.EPISODE -> { phase = Phase.VERIFY; waits = 0 }
            else -> {}
        }
    }

    /** Gemma'ya sorulduktan sonra aşamayı ilerletmek için (ör. arama kutusu yazıldıysa) */
    fun afterLlmAction(a: UiAction) {
        if (a is UiAction.Type && phase in setOf(Phase.START, Phase.FIND_SEARCH, Phase.TYPE)) phase = Phase.SUBMIT
    }
}
