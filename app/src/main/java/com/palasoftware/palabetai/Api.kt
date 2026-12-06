package com.palasoftware.palabetai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal data class LeagueInfo(val code: String, val name: String, val flag: String, val country: String)

internal val leagues = listOf(
    LeagueInfo("TR1", "Süper Lig", "🇹🇷", "Türkiye"),
    LeagueInfo("PLFREE", "Premier League", "🏴", "İngiltere"),
    LeagueInfo("LALIGA", "La Liga", "🇪🇸", "İspanya"),
    LeagueInfo("BL1", "Bundesliga", "🇩🇪", "Almanya"),
    LeagueInfo("BL2", "2. Bundesliga", "🇩🇪", "Almanya"),
    LeagueInfo("UCL", "Şampiyonlar Ligi", "🇪🇺", "Avrupa"),
    LeagueInfo("UEL", "Avrupa Ligi", "🇪🇺", "Avrupa"),
    LeagueInfo("NLA", "Uluslar Ligi A", "🌍", "Uluslararası"),
    LeagueInfo("BL3", "3. Liga", "🇩🇪", "Almanya"),
    LeagueInfo("DFB", "Almanya Kupası", "🇩🇪", "Almanya"),
    LeagueInfo("WBL", "Kadınlar Bundesliga", "🇩🇪", "Almanya"),
    LeagueInfo("RLN", "Regionalliga Nord", "🇩🇪", "Almanya"),
    LeagueInfo("RLNO", "Regionalliga Nordost", "🇩🇪", "Almanya"),
)
internal fun leagueInfo(code: String) = leagues.firstOrNull { it.code == code } ?: LeagueInfo(code, code, "⚽", "")

/** Leagues the server can research (old or new model). */
internal val researchLeagues = setOf("BL1", "BL2", "BL3", "UCL", "UEL", "DFB", "PLFREE", "LALIGA", "WBL", "NLA", "RLN", "RLNO", "TR1")

internal data class Match(val id: String, val home: String, val away: String, val utc: String, val status: String)
internal data class Fixtures(val matches: List<Match>, val source: String, val fetched: String)
internal data class Analysis(val home: Double, val draw: Double, val away: Double, val btts: Double, val over: Double, val under: Double,
                             val homeSample: Int, val awaySample: Int, val homeGoals: Double?, val awayGoals: Double?, val method: String)

// ------------------------------------------------------------------ formatting

internal fun local(value: String): String = try {
    DateTimeFormatter.ofPattern("dd.MM.yyyy • HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(value))
} catch (_: Exception) { value }

internal fun timeOnly(value: String): String = try {
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(value))
} catch (_: Exception) { "" }

internal fun matchDay(value: String): LocalDate? = try { Instant.parse(value).atZone(ZoneId.systemDefault()).toLocalDate() } catch (_: Exception) { null }

private val trLocale = Locale("tr", "TR")
internal fun dayLabel(day: LocalDate): String {
    val diff = ChronoUnit.DAYS.between(LocalDate.now(), day)
    return when (diff) {
        0L -> "Bugün"
        1L -> "Yarın"
        else -> day.format(DateTimeFormatter.ofPattern("d MMMM EEEE", trLocale))
    }
}

internal fun percentage(n: Double): String = if (n.isNaN()) "—" else String.format(Locale.US, "%.1f%%", n * 100)
internal fun pct0(n: Double): String = if (n.isNaN()) "—" else String.format(Locale.US, "%.0f%%", n * 100)

/** Name key used to match the same team across data providers. */
internal fun nameKey(s: String): String =
    Normalizer.normalize(s.lowercase(trLocale).replace('ı', 'i'), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("\\b(fk|fc|sk|as|ac|cf|sc|jk)\\b"), "").replace(Regex("[^a-z0-9]"), "")

internal fun sameTeam(a: String, b: String): Boolean {
    val x = nameKey(a); val y = nameKey(b)
    if (x.isEmpty() || y.isEmpty()) return false
    if (x == y) return true
    val n = minOf(5, x.length, y.length)
    return n >= 4 && (x.startsWith(y.take(n)) || y.startsWith(x.take(n)))
}

// ------------------------------------------------------------------ network

internal val httpCache = mutableMapOf<String, Pair<Long, String>>()
internal val httpCacheLock = Any()

internal class ApiException(message: String) : Exception(message)

internal fun friendlyError(e: Throwable): String = when (e) {
    is UnknownHostException -> "İnternet bağlantısı yok. Bağlantını kontrol edip tekrar dene."
    is SocketTimeoutException -> "Sunucu yanıt vermedi. Ücretsiz sunucu uykudan uyanıyor olabilir; 30-60 saniye sonra tekrar dene."
    is ApiException -> e.message ?: "Sunucu hatası"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "Beklenmeyen bir hata oluştu."
}

internal fun request(url: String, forceRefresh: Boolean = false): JSONObject {
    val now = System.currentTimeMillis()
    if (!forceRefresh) synchronized(httpCacheLock) {
        val cached = httpCache[url]
        val ttl = if (url.contains("/research/") || url.contains("/v3/")) 600000L else 180000L
        if (cached != null && now - cached.first < ttl) return JSONObject(cached.second)
    }
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 15000
    conn.readTimeout = if (url.contains("/v3/backtest") || url.contains("/validation")) 120000 else 60000
    try {
        val code = conn.responseCode
        if (code != 200) throw ApiException(when (code) {
            404 -> "Bu veri sunucuda bulunamadı. Sunucu güncel değilse birkaç dakika sonra tekrar dene."
            400 -> "Bu lig için analiz desteklenmiyor."
            in 500..599 -> "Veri sağlayıcısına şu an ulaşılamıyor (HTTP $code). Biraz sonra tekrar dene."
            else -> "Sunucu hatası (HTTP $code)"
        })
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        synchronized(httpCacheLock) {
            if (httpCache.size > 150) httpCache.clear()
            httpCache[url] = System.currentTimeMillis() to body
        }
        return JSONObject(body)
    } finally { conn.disconnect() }
}

internal suspend fun loadFixtures(base: String, league: String, forceRefresh: Boolean = false): Fixtures = withContext(Dispatchers.IO) {
    require(base.startsWith("https://")) { "HTTPS adresi gerekli" }
    val j = request("${base.trimEnd('/')}/fixtures/$league", forceRefresh)
    if (j.optString("mode") != "provider") throw ApiException("Sağlayıcı verisi doğrulanamadı")
    val arr = j.getJSONArray("matches")
    val matches = (0 until arr.length()).mapNotNull { i ->
        val m = arr.getJSONObject(i)
        val h = m.optString("home"); val a = m.optString("away")
        if (h.isBlank() || a.isBlank()) null else Match(m.optString("id"), h, a, m.optString("utc_date"), m.optString("status"))
    }
    Fixtures(matches, j.optString("source"), j.optString("fetched_at"))
}

/** Quick 1X2 probabilities for the match list (engine leagues only). */
internal suspend fun loadQuickPredictions(base: String, league: String, forceRefresh: Boolean = false): List<JSONObject> = withContext(Dispatchers.IO) {
    if (league !in engineLeagues) return@withContext emptyList()
    try {
        val arr = request("${base.trimEnd('/')}/v3/upcoming/$league?days=10", forceRefresh).optJSONArray("matches") ?: return@withContext emptyList()
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (_: Exception) { emptyList() }
}

internal fun findQuick(list: List<JSONObject>, m: Match): JSONObject? =
    list.firstOrNull { sameTeam(it.optString("home"), m.home) && sameTeam(it.optString("away"), m.away) }

internal fun parseAnalysis(response: JSONObject): Analysis? {
    val j = response.optJSONObject("analysis") ?: return null
    val p = j.optJSONObject("probabilities") ?: return null
    val n = j.optJSONObject("sample"); val goals = j.optJSONObject("goal_rates")
    return Analysis(p.optDouble("home"), p.optDouble("draw"), p.optDouble("away"), p.optDouble("btts"), p.optDouble("over25"), p.optDouble("under25"),
        n?.optInt("home") ?: 0, n?.optInt("away") ?: 0,
        goals?.optDouble("home")?.takeUnless { it.isNaN() }, goals?.optDouble("away")?.takeUnless { it.isNaN() },
        j.optString("method", "Poisson + geçmiş gol ortalamaları"))
}
