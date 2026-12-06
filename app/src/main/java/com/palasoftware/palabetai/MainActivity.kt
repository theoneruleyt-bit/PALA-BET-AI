package com.palasoftware.palabetai

import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private lateinit var appPrefs: SharedPreferences

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appPrefs = getSharedPreferences("pala_ai_score", MODE_PRIVATE)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.rgb(7, 17, 30)
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.rgb(17, 31, 46)
        setContent { PalaTheme { App() } }
    }
}

private val dayFilters = listOf("Bugün", "Yarın", "7 gün", "Tümü")

@Composable
private fun App() {
    val base = BuildConfig.API_BASE_URL
    val prefs = remember { appPrefs }
    var league by remember { mutableStateOf(prefs.getString("default_league", "TR1") ?: "TR1") }
    var section by remember { mutableIntStateOf(0) }
    var dayFilter by remember { mutableIntStateOf(prefs.getInt("default_day", 2)) }
    var favorites by remember { mutableStateOf(prefs.getStringSet("favorites", emptySet())?.toSet() ?: emptySet()) }
    var compactCards by remember { mutableStateOf(prefs.getBoolean("compact_cards", false)) }
    var showSource by remember { mutableStateOf(prefs.getBoolean("show_source", true)) }
    var networkOk by remember { mutableStateOf<Boolean?>(null) }

    var fixtures by remember { mutableStateOf<Fixtures?>(null) }
    var quick by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Match?>(null) }

    fun toggleFavorite(m: Match) {
        val key = "$league:${m.id}"
        favorites = if (key in favorites) favorites - key else favorites + key
        prefs.edit().putStringSet("favorites", favorites).apply()
    }

    LaunchedEffect(league, refresh) {
        selected = null; error = null
        if (base.isBlank()) return@LaunchedEffect
        loading = true
        try {
            fixtures = loadFixtures(base, league, refresh > 0)
            networkOk = true
        } catch (e: Exception) {
            fixtures = null; error = friendlyError(e); networkOk = false
        } finally { loading = false }
        quick = loadQuickPredictions(base, league, refresh > 0)
    }

    BackHandler(enabled = selected != null) { selected = null }
    BackHandler(enabled = selected == null && section != 0) { section = 0 }

    Scaffold(
        containerColor = bg,
        bottomBar = {
            if (selected == null) NavigationBar(containerColor = surface, tonalElevation = 0.dp) {
                listOf("Maçlar" to Icons.Filled.SportsSoccer, "Favoriler" to Icons.Filled.Star, "Ligler" to Icons.Filled.EmojiEvents,
                    "Analiz" to Icons.Filled.Insights, "Ayarlar" to Icons.Filled.Settings).forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(selected = section == i, onClick = { section = i }, icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = bg, selectedTextColor = mint, indicatorColor = mint,
                            unselectedIconColor = muted, unselectedTextColor = muted))
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) {
            val match = selected
            if (match != null) {
                MatchDetailScreen(base, league, match, onBack = { selected = null },
                    isFavorite = "$league:${match.id}" in favorites, onFavorite = { toggleFavorite(match) })
            } else when (section) {
                0, 1 -> MatchesScreen(
                    base = base, league = league, favoritesOnly = section == 1, fixtures = fixtures, quick = quick, loading = loading,
                    error = error, dayFilter = if (section == 1) 3 else dayFilter, favorites = favorites, compact = compactCards,
                    showSource = showSource,
                    onDayFilter = { dayFilter = it }, onLeague = { league = it }, onRefresh = { refresh++ },
                    onOpen = { selected = it }, onFavorite = { toggleFavorite(it) })
                2 -> LeaguesScreen(league) { league = it; section = 0 }
                3 -> AnalysisCenter(base, league, leagueInfo(league).let { "${it.flag} ${it.name}" }, Modifier.fillMaxSize())
                else -> SettingsScreen(
                    league = league, dayFilter = dayFilter, compact = compactCards, showSource = showSource, networkOk = networkOk,
                    onDefaultLeague = { league = it; prefs.edit().putString("default_league", it).apply() },
                    onDefaultDay = { dayFilter = it; prefs.edit().putInt("default_day", it).apply() },
                    onCompact = { compactCards = it; prefs.edit().putBoolean("compact_cards", it).apply() },
                    onShowSource = { showSource = it; prefs.edit().putBoolean("show_source", it).apply() },
                    onClearCache = { synchronized(httpCacheLock) { httpCache.clear() }; refresh++ })
            }
        }
    }
}

// ================================================================== header

@Composable
internal fun AppHeader(trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(mint.copy(alpha = .15f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.SportsSoccer, contentDescription = null, tint = mint, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("PALA AI SCORE", color = white, fontSize = 17.sp, fontWeight = FontWeight.Black, letterSpacing = .5.sp)
            Text("Veriye dayalı futbol analizi", color = muted, fontSize = 11.sp)
        }
        trailing()
    }
}

// ================================================================== league picker

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LeagueSheet(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = surface) {
        Text("Lig seç", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            items(leagues) { l -> LeagueRow(l, l.code == current) { onPick(l.code) } }
        }
    }
}

@Composable
private fun LeagueRow(l: LeagueInfo, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(l.flag, fontSize = 22.sp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(l.name, color = if (selected) mint else white, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(l.country, color = muted, fontSize = 12.sp)
        }
        if (l.code in engineLeagues) Pill("Gelişmiş model", mint)
        if (selected) { Spacer(Modifier.width(8.dp)); Icon(Icons.Filled.CheckCircle, contentDescription = "Seçili", tint = mint) }
    }
}

// ================================================================== matches

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatchesScreen(
    base: String, league: String, favoritesOnly: Boolean, fixtures: Fixtures?, quick: List<JSONObject>, loading: Boolean,
    error: String?, dayFilter: Int, favorites: Set<String>, compact: Boolean, showSource: Boolean,
    onDayFilter: (Int) -> Unit, onLeague: (String) -> Unit, onRefresh: () -> Unit, onOpen: (Match) -> Unit, onFavorite: (Match) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(false) }
    val info = leagueInfo(league)
    val today = LocalDate.now()
    val filtered = remember(fixtures, dayFilter, search, favorites, favoritesOnly, league) {
        fixtures?.matches.orEmpty().filter { m ->
            val day = matchDay(m.utc)
            val days = if (day != null) ChronoUnit.DAYS.between(today, day) else -1L
            m.status != "FINISHED" && days >= 0 &&
                (dayFilter == 3 || (dayFilter == 0 && days == 0L) || (dayFilter == 1 && days == 1L) || (dayFilter == 2 && days < 7)) &&
                (search.isBlank() || m.home.contains(search, true) || m.away.contains(search, true)) &&
                (!favoritesOnly || "$league:${m.id}" in favorites)
        }.sortedBy { it.utc }
    }
    val grouped = filtered.groupBy { matchDay(it.utc) }

    if (sheet) LeagueSheet(league, onPick = { onLeague(it); sheet = false }, onDismiss = { sheet = false })

    PullToRefreshBox(isRefreshing = loading && fixtures != null, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                AppHeader {
                    IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) search = "" }) {
                        Icon(if (searchOpen) Icons.Filled.Close else Icons.Filled.Search, contentDescription = "Ara", tint = muted)
                    }
                    IconButton(onClick = onRefresh, enabled = !loading) { Icon(Icons.Filled.Refresh, contentDescription = "Yenile", tint = muted) }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(if (favoritesOnly) "Favoriler" else "Maçlar", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(10.dp))
                    Surface(onClick = { sheet = true }, shape = RoundedCornerShape(14.dp), color = surface,
                        border = androidx.compose.foundation.BorderStroke(1.dp, line), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(info.flag, fontSize = 20.sp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(info.name, color = white, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(if (league in engineLeagues) "${info.country} • Gelişmiş model + değer analizi" else "${info.country} • Temel analiz",
                                    color = muted, fontSize = 11.sp)
                            }
                            Icon(Icons.Filled.UnfoldMore, contentDescription = "Lig değiştir", tint = mint)
                        }
                    }
                    if (searchOpen) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(value = search, onValueChange = { search = it }, placeholder = { Text("Takım ara") }, singleLine = true,
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = muted) },
                            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                    }
                    if (!favoritesOnly) {
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            dayFilters.forEachIndexed { i, label ->
                                FilterChip(selected = dayFilter == i, onClick = { onDayFilter(i) }, label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = mint, selectedLabelColor = bg, labelColor = white),
                                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = dayFilter == i, borderColor = line))
                            }
                        }
                    }
                    if (showSource && fixtures != null) {
                        Spacer(Modifier.height(6.dp))
                        Text("Kaynak: ${fixtures.source} • ${local(fixtures.fetched)}", color = muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            when {
                base.isBlank() -> item { Box(Modifier.padding(16.dp)) { MessageCard("Kurulum bekleniyor", "APK'ya HTTPS sunucu adresi eklenmemiş.") } }
                loading && fixtures == null -> items(4) { SkeletonCard() }
                error != null -> item { EmptyState(Icons.Filled.CloudOff, "Maçlar yüklenemedi", error, "Tekrar dene", onRefresh) }
                filtered.isEmpty() -> item {
                    if (favoritesOnly) EmptyState(Icons.Filled.StarBorder, "Favori maç yok", "Maç kartlarındaki yıldıza dokunarak favorilere ekleyebilirsin.")
                    else EmptyState(Icons.Filled.EventBusy, "Yaklaşan maç yok", "Bu tarih aralığında maç bulunamadı.",
                        if (dayFilter != 3) "Tüm maçları göster" else null, if (dayFilter != 3) ({ onDayFilter(3) }) else null)
                }
                else -> grouped.forEach { (day, list) ->
                    item(key = "h-$day") {
                        Text(day?.let { dayLabel(it) } ?: "Tarih belirsiz", color = mint, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 6.dp))
                    }
                    items(list, key = { it.id }) { m ->
                        MatchCard(m, findQuick(quick, m), "$league:${m.id}" in favorites, compact, onClick = { onOpen(m) }, onFavorite = { onFavorite(m) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SkeletonCard() {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().height(92.dp).clip(RoundedCornerShape(16.dp)).background(surface))
}

@Composable
private fun MatchCard(m: Match, quick: JSONObject?, favorite: Boolean, compact: Boolean, onClick: () -> Unit, onFavorite: () -> Unit) {
    val p = quick?.optJSONObject("probabilities")
    val rec = quick?.optJSONObject("value")?.optJSONObject("recommendation")
    Card(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (rec != null) mint else line.copy(alpha = .6f))) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = if (compact) 9.dp else 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(52.dp)) {
                    Text(timeOnly(m.utc), color = white, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    if (rec != null) Text("DEĞER", color = mint, fontSize = 9.sp, fontWeight = FontWeight.Black)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 7.dp)) {
                    TeamLine(m.home, compact)
                    TeamLine(m.away, compact)
                }
                IconButton(onClick = onFavorite) {
                    Icon(if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder, contentDescription = "Favori", tint = if (favorite) gold else muted)
                }
            }
            if (p != null && !compact) {
                Spacer(Modifier.height(10.dp))
                ProbBar(p.optDouble("home"), p.optDouble("draw"), p.optDouble("away"), height = 6.dp)
                Spacer(Modifier.height(5.dp))
                ProbLegend(p.optDouble("home"), p.optDouble("draw"), p.optDouble("away"))
            }
        }
    }
}

@Composable
private fun TeamLine(name: String, compact: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TeamBadge(name, if (compact) 22.dp else 26.dp)
        Spacer(Modifier.width(10.dp))
        Text(name, color = white, fontSize = if (compact) 14.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ================================================================== match detail

@Composable
private fun MatchDetailScreen(base: String, league: String, match: Match, onBack: () -> Unit, isFavorite: Boolean, onFavorite: () -> Unit) {
    var research by remember(match.id) { mutableStateOf<JSONObject?>(null) }
    var loading by remember(match.id) { mutableStateOf(false) }
    var error by remember(match.id) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var tab by remember(match.id) { mutableIntStateOf(0) }
    val supported = league in researchLeagues || league.startsWith("TR:")
    LaunchedEffect(match.id, league, retry) {
        research = null; error = null
        if (base.isBlank() || !supported) return@LaunchedEffect
        loading = true
        try { research = withContext(Dispatchers.IO) { request("${base.trimEnd('/')}/research/$league/${match.id}", retry > 0) } }
        catch (e: Exception) { error = friendlyError(e) }
        finally { loading = false }
    }
    val a = research?.let { parseAnalysis(it) }
    val tabs = buildList {
        add("Özet"); add("Değer"); add("Goller")
        if (league == "TR1") add("Korner & Kart")
        add("H2H")
    }
    val info = leagueInfo(league)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri", tint = white) }
            Text("${info.flag} ${info.name}", color = white, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton(onClick = onFavorite) { Icon(if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder, contentDescription = "Favori", tint = if (isFavorite) gold else muted) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { MatchHero(match, a) }
            val r = research
            when {
                !supported -> item { MessageCard("Analiz yok", "Bu lig için tahmin modeli bulunmuyor. Fikstür bilgisi gösteriliyor.") }
                loading -> item {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Geçmiş maçlar analiz ediliyor…", color = white)
                        }
                    }
                }
                error != null -> item { MessageCard("Analiz alınamadı", error ?: "", "Tekrar dene") { retry++ } }
                a == null || r == null -> item { MessageCard("Yeterli veri yok", "Bu maç için yeterli geçmiş sonuç bulunamadı; olasılık gösterilmiyor.") }
                else -> {
                    item {
                        ScrollableTabRow(selectedTabIndex = tab.coerceIn(0, tabs.lastIndex), containerColor = bg, contentColor = mint, edgePadding = 0.dp, divider = {}) {
                            tabs.forEachIndexed { i, label ->
                                Tab(selected = tab == i, onClick = { tab = i },
                                    text = { Text(label, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal) },
                                    selectedContentColor = mint, unselectedContentColor = muted)
                            }
                        }
                    }
                    when (tabs.getOrNull(tab)) {
                        "Özet" -> {
                            item { ModelInsightPanel(r, match.home, match.away) }
                            item { MarketsSummary(a) }
                            item { AnalysisNote(a, r) }
                        }
                        "Değer" -> item { ValuePanel(base, league, match.home, match.away, r.optJSONObject("value")) }
                        "Goller" -> item { GoalMarkets(r) }
                        "Korner & Kart" -> item { EventMarkets(r.optJSONObject("event_markets")) }
                        "H2H" -> item { HeadToHead(r.optJSONObject("analysis")?.optJSONArray("h2h"), match.home, match.away) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchHero(m: Match, a: Analysis?) {
    Panel {
        Text(local(m.utc), color = muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            HeroTeam(m.home, Modifier.weight(1f))
            Text("VS", color = muted, fontSize = 16.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 6.dp))
            HeroTeam(m.away, Modifier.weight(1f))
        }
        if (a != null) {
            Spacer(Modifier.height(16.dp))
            ProbBar(a.home, a.draw, a.away, height = 10.dp)
            Spacer(Modifier.height(8.dp))
            ProbLegend(a.home, a.draw, a.away, big = true)
            Row(Modifier.fillMaxWidth()) {
                Text("Ev sahibi", color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Text("Beraberlik", color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                Text("Deplasman", color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun HeroTeam(name: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        TeamBadge(name, 56.dp)
        Spacer(Modifier.height(8.dp))
        Text(name, color = white, fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MarketsSummary(a: Analysis) {
    Panel {
        SectionLabel("Popüler pazarlar")
        Spacer(Modifier.height(10.dp))
        Text("Çifte şans", color = white, fontWeight = FontWeight.SemiBold)
        BarLine("1X", a.home + a.draw, mint); BarLine("X2", a.draw + a.away, purple); BarLine("12", a.home + a.away, gold)
        Spacer(Modifier.height(8.dp))
        Text("Toplam gol 2.5", color = white, fontWeight = FontWeight.SemiBold)
        BarLine("Üst", a.over, mint); BarLine("Alt", a.under, muted)
        Spacer(Modifier.height(8.dp))
        Text("Karşılıklı gol", color = white, fontWeight = FontWeight.SemiBold)
        BarLine("Var", a.btts, mint); BarLine("Yok", 1 - a.btts, muted)
    }
}

@Composable
private fun AnalysisNote(a: Analysis, r: JSONObject) {
    Panel {
        SectionLabel("Model hakkında")
        Spacer(Modifier.height(8.dp))
        val advanced = a.method.contains("Dixon")
        Text(if (advanced) "Son 4 sezonun sonuçlarından; rakip gücü, ev sahibi avantajı ve form ağırlığı hesaba katılarak üretildi. Yöntem geçmiş sezonlarda test edildi (Analiz → Model karnesi)."
             else "Bu sezonun geçmiş sonuçlarından hesaplanan temel olasılıklar.", color = white, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Text("Kaynak: ${r.optString("source")}", color = muted, fontSize = 11.sp)
        Text("Olasılıklar tahmindir, kesin sonuç veya kazanç garantisi değildir.", color = muted, fontSize = 11.sp)
    }
}

@Composable
private fun GoalMarkets(r: JSONObject) {
    val mk = r.optJSONObject("markets")
    if (mk == null) { MessageCard("Pazar verisi yok", "Gol pazarları hesaplanamadı."); return }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        mk.optJSONObject("goal_lines")?.let { gl ->
            Panel {
                SectionLabel("Toplam gol • Üst olasılığı")
                Spacer(Modifier.height(6.dp))
                gl.keys().asSequence().toList().sortedBy { it.toDoubleOrNull() ?: 99.0 }.forEach { k ->
                    BarLine("$k Üst", gl.optJSONObject(k)?.optDouble("over") ?: Double.NaN, mint)
                }
            }
        }
        mk.optJSONObject("team_goals")?.let { tg ->
            val names = listOf("home_over_0_5" to "Ev 0.5 Üst", "home_over_1_5" to "Ev 1.5 Üst", "away_over_0_5" to "Dep 0.5 Üst", "away_over_1_5" to "Dep 1.5 Üst")
            Panel {
                SectionLabel("Takım golleri")
                Spacer(Modifier.height(6.dp))
                names.forEach { (k, l) -> if (tg.has(k)) BarLine(l, tg.optDouble(k), purple) }
            }
        }
        mk.optJSONArray("correct_score_top5")?.let { cs ->
            Panel {
                SectionLabel("En olası skorlar")
                Spacer(Modifier.height(6.dp))
                for (i in 0 until cs.length()) cs.optJSONObject(i)?.let { BarLine(it.optString("score"), it.optDouble("probability"), gold) }
            }
        }
    }
}

@Composable
private fun EventMarkets(event: JSONObject?) {
    Panel {
        SectionLabel("Korner ve kart")
        Spacer(Modifier.height(8.dp))
        listOf("corners" to "Toplam korner", "yellow_cards" to "Sarı kart", "red_cards" to "Kırmızı kart").forEach { (key, label) ->
            Text(label, color = white, fontWeight = FontWeight.SemiBold)
            val m = event?.optJSONObject(key)
            if (m?.optString("status") == "estimated") {
                Text("Ortalama ${m.optDouble("average")} • ${m.optInt("sample")} maç", color = muted, fontSize = 12.sp)
                val over = m.optJSONObject("over")
                over?.keys()?.asSequence()?.toList()?.sortedBy { it.toDoubleOrNull() ?: 99.0 }?.forEach { BarLine("$it Üst", over.optDouble(it), mint) }
            } else Text("Yeterli veri yok.", color = muted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
        }
        Text("Geçmiş maç ortalamalarından hesaplanan deneysel tahminlerdir.", color = muted, fontSize = 11.sp)
    }
}

@Composable
private fun HeadToHead(arr: org.json.JSONArray?, home: String, away: String) {
    fun display(n: String) = when { sameTeam(n, home) -> home; sameTeam(n, away) -> away; else -> n }
    Panel {
        SectionLabel("Son karşılaşmalar • galibiyetler")
        Spacer(Modifier.height(8.dp))
        if (arr == null || arr.length() == 0) {
            Text(if (arr == null) "Sunucu güncellendiğinde son karşılaşmalar burada görünecek." else "Son 4 sezonda bu iki takım karşılaşmamış.", color = muted, fontSize = 13.sp)
            return@Panel
        }
        var w = 0; var d = 0; var l = 0
        val rows = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        rows.forEach { g ->
            val homeIsTeam = sameTeam(g.optString("home"), home)
            val gf = if (homeIsTeam) g.optInt("hg") else g.optInt("ag")
            val ga = if (homeIsTeam) g.optInt("ag") else g.optInt("hg")
            if (gf > ga) w++ else if (gf == ga) d++ else l++
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CountTile(home, "$w", mint, Modifier.weight(1f))
            CountTile("Beraberlik", "$d", muted, Modifier.weight(1f))
            CountTile(away, "$l", purple, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        rows.forEach { g ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(g.optString("date"), color = muted, fontSize = 11.sp, modifier = Modifier.width(78.dp))
                Text(display(g.optString("home")), color = white, fontSize = 13.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${g.optInt("hg")} - ${g.optInt("ag")}", color = gold, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 10.dp))
                Text(display(g.optString("away")), color = white, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider(color = line.copy(alpha = .5f))
        }
    }
}

@Composable
private fun CountTile(title: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(surface2).padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(title, color = muted, fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center, lineHeight = 13.sp)
    }
}

// ================================================================== leagues

@Composable
private fun LeaguesScreen(current: String, onPick: (String) -> Unit) {
    val advanced = leagues.filter { it.code in engineLeagues }
    val basic = leagues.filter { it.code !in engineLeagues }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { AppHeader() }
        item { Text("Ligler", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 16.dp)) }
        item { Text("Bir lige dokun, maçları açılsın.", color = muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        item { SectionLabel("Gelişmiş model • değer analizi", Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp)) }
        item { Panel(Modifier.padding(horizontal = 16.dp)) { advanced.forEach { l -> LeagueRow(l, l.code == current) { onPick(l.code) } } } }
        item { SectionLabel("Temel analiz", Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp)) }
        item { Panel(Modifier.padding(horizontal = 16.dp)) { basic.forEach { l -> LeagueRow(l, l.code == current) { onPick(l.code) } } } }
    }
}

// ================================================================== settings

@Composable
private fun SettingsScreen(
    league: String, dayFilter: Int, compact: Boolean, showSource: Boolean, networkOk: Boolean?,
    onDefaultLeague: (String) -> Unit, onDefaultDay: (Int) -> Unit, onCompact: (Boolean) -> Unit,
    onShowSource: (Boolean) -> Unit, onClearCache: () -> Unit,
) {
    var sheet by remember { mutableStateOf(false) }
    if (sheet) LeagueSheet(league, onPick = { onDefaultLeague(it); sheet = false }, onDismiss = { sheet = false })
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        AppHeader()
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Ayarlar", style = MaterialTheme.typography.headlineMedium)
            Panel {
                SectionLabel("Bağlantı")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (networkOk == false) Icons.Filled.CloudOff else Icons.Filled.CloudDone, contentDescription = null,
                        tint = when (networkOk) { true -> mint; false -> danger; else -> muted })
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(when (networkOk) { true -> "Sunucuya bağlı"; false -> "Bağlantı sorunu"; else -> "Bekleniyor" }, color = white)
                        Text("Güvenli bağlantı (HTTPS)", color = muted, fontSize = 11.sp)
                    }
                }
            }
            Panel {
                SectionLabel("Tercihler")
                Row(Modifier.fillMaxWidth().clickable { sheet = true }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Varsayılan lig", color = white)
                        Text(leagueInfo(league).let { "${it.flag} ${it.name}" }, color = muted, fontSize = 12.sp)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = muted)
                }
                HorizontalDivider(color = line.copy(alpha = .5f))
                Text("Varsayılan tarih aralığı", color = white, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    dayFilters.forEachIndexed { i, l ->
                        FilterChip(selected = dayFilter == i, onClick = { onDefaultDay(i) }, label = { Text(l) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = mint, selectedLabelColor = bg, labelColor = white))
                    }
                }
            }
            Panel {
                SectionLabel("Görünüm")
                SettingSwitch("Kompakt maç kartları", "Daha fazla maç; olasılık çubuğu gizlenir", compact, onCompact)
                HorizontalDivider(color = line.copy(alpha = .5f))
                SettingSwitch("Veri kaynağını göster", "Fikstürün geldiği kaynak ve saat", showSource, onShowSource)
            }
            Panel {
                SectionLabel("Veri")
                Text("Fikstürler 3 dakika, analizler 10 dakika önbellekte tutulur. Listeyi aşağı çekerek de yenileyebilirsin.",
                    color = muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                OutlinedButton(onClick = onClearCache, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { Text("Önbelleği temizle ve yenile", color = mint) }
            }
            Panel {
                SectionLabel("Sorumlu oyun")
                Spacer(Modifier.height(8.dp))
                Text("Model olasılık üretir, sonuç garanti etmez. Bahis şirketlerinin oranları da güçlü modellere dayanır; uzun vadede kazanmak zordur. Öneriler yalnızca geçmiş testte işe yaradığı kanıtlanan liglerde gösterilir. Kaybetmeyi göze alamayacağın parayla oynama.",
                    color = white, fontSize = 13.sp)
            }
            Text("PALA AI SCORE ${BuildConfig.VERSION_NAME}", color = muted, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp))
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, color = white); Text(subtitle, color = muted, fontSize = 12.sp) }
        Switch(checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = bg, checkedTrackColor = mint, uncheckedTrackColor = surface2, uncheckedBorderColor = line))
    }
}
