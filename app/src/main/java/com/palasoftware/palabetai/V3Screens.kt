package com.palasoftware.palabetai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

private val win = Color(0xFF34D6A1)
private val drawC = Color(0xFFFFCB56)
private val loss = Color(0xFFFF6B6B)

/** Leagues the V3 prediction engine (Dixon-Coles) supports on the server. */
internal val engineLeagues = setOf("TR1", "BL1", "BL2", "PLFREE", "LALIGA", "PL", "PD", "SA", "FL1")

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
private fun f2(x: Double) = String.format(Locale.US, "%.2f", x)
private fun signedPct(x: Double) = (if (x > 0) "+" else "") + String.format(Locale.US, "%.1f%%", x * 100)

// ------------------------------------------------------------------ small parts

@Composable
internal fun FormRow(label: String, form: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
        Text(label, color = white, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (form.isBlank()) Text("veri yok", color = muted, fontSize = 12.sp)
        form.forEach { c ->
            val col = when (c) { 'G' -> win; 'B' -> drawC; else -> loss }
            Box(Modifier.padding(start = 4.dp).size(22.dp).clip(RoundedCornerShape(6.dp)).background(col.copy(alpha = .22f))
                .border(1.dp, col, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                Text(c.toString(), color = col, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun ConfidenceBadge(level: String) {
    val col = when (level) { "yüksek" -> win; "orta" -> drawC; else -> loss }
    Text("Veri güveni: ${level.ifBlank { "bilinmiyor" }}", color = col, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(col.copy(alpha = .15f)).padding(horizontal = 8.dp, vertical = 4.dp))
}

/** Model insights panel for the match detail: expected goals, form, confidence. */
@Composable
internal fun ModelInsightPanel(response: JSONObject?, home: String, away: String) {
    val a = response?.optJSONObject("analysis") ?: return
    val xg = a.optJSONObject("goal_rates")
    val form = a.optJSONObject("form")
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("MODEL GÖRÜŞÜ", color = mint, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            a.optString("confidence").takeIf { it.isNotBlank() }?.let { ConfidenceBadge(it) }
        }
        Spacer(Modifier.height(10.dp))
        if (xg != null) {
            Text("Beklenen gol", color = white, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("$home  ${f2(xg.optDouble("home"))}", color = mint, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${f2(xg.optDouble("away"))}  $away", color = purple, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (form != null) {
            Spacer(Modifier.height(6.dp))
            Text("Son 5 maç (G galibiyet, B beraberlik, M mağlubiyet)", color = muted, fontSize = 11.sp)
            FormRow(home, form.optString("home"))
            FormRow(away, form.optString("away"))
        }
    }
}

// ------------------------------------------------------------------ value panel

@Composable
private fun ValueTable(value: JSONObject) {
    val rows = value.optJSONArray("outcomes") ?: return
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        listOf("", "Model", "Piyasa", "Oran", "Değer").forEachIndexed { i, h ->
            Text(h, color = muted, fontSize = 11.sp, modifier = Modifier.weight(if (i == 0) .6f else 1f), textAlign = if (i == 0) TextAlign.Start else TextAlign.End)
        }
    }
    for (i in 0 until rows.length()) {
        val r = rows.getJSONObject(i)
        val ev = r.optDouble("expected_value")
        val isValue = r.optBoolean("value")
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (isValue) win.copy(alpha = .14f) else Color.Transparent).padding(vertical = 6.dp)) {
            Text(r.optString("outcome"), color = white, fontWeight = FontWeight.Bold, modifier = Modifier.weight(.6f).padding(start = 4.dp))
            Text(percentage(r.optDouble("model_probability")), color = white, fontSize = 13.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
            Text(percentage(r.optDouble("market_probability")), color = muted, fontSize = 13.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
            Text(f2(r.optDouble("odds")), color = white, fontSize = 13.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
            Text(signedPct(ev), color = if (isValue) win else if (ev > 0) drawC else muted, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).padding(end = 4.dp), textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun ValueVerdict(value: JSONObject) {
    val rec = value.optJSONObject("recommendation")
    Spacer(Modifier.height(10.dp))
    if (rec != null) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(win.copy(alpha = .15f)).border(1.dp, win, RoundedCornerShape(12.dp)).padding(12.dp)) {
            Text("DEĞERLİ SEÇİM: ${rec.optString("outcome")} @ ${f2(rec.optDouble("odds"))}", color = win, fontWeight = FontWeight.Black, fontSize = 16.sp)
            Text("Beklenen değer ${signedPct(rec.optDouble("expected_value"))} • Önerilen miktar: kasanın %${f2(rec.optDouble("stake_pct"))}'i", color = white, fontSize = 13.sp)
        }
    } else {
        Text(value.optString("message", "Değer bulunamadı"), color = drawC, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
    Spacer(Modifier.height(6.dp))
    Text(value.optString("rule"), color = muted, fontSize = 11.sp)
    val margin = value.optDouble("bookmaker_margin")
    if (!margin.isNaN()) Text("Bahis şirketi kâr payı: %${f2(margin * 100)}", color = muted, fontSize = 11.sp)
}

/**
 * Value analysis for a match. Uses odds from the server when it has them,
 * otherwise lets the user type the odds from their own betting slip.
 */
@Composable
internal fun ValuePanel(base: String, league: String, home: String, away: String, serverValue: JSONObject?) {
    var custom by remember(home, away) { mutableStateOf<JSONObject?>(null) }
    var o1 by remember(home, away) { mutableStateOf("") }
    var ox by remember(home, away) { mutableStateOf("") }
    var o2 by remember(home, away) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val shown = custom ?: serverValue?.takeIf { it.optString("status") == "ok" }
    Panel {
        Text("DEĞER ANALİZİ • MODEL vs BAHİS ORANI", color = mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Model olasılığı oranın ima ettiğinden yüksekse bahis 'değerli'dir. Kazanmanın tek sürdürülebilir yolu budur.", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        if (shown != null) {
            if (custom != null) Text("Senin girdiğin oranlarla", color = drawC, fontSize = 12.sp)
            ValueTable(shown)
            ValueVerdict(shown)
        } else {
            Text("Bu maç için sunucuda oran yok. Kuponundaki oranları gir:", color = white, fontSize = 13.sp)
        }
        if (league in engineLeagues) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(Triple("1", o1) { s: String -> o1 = s }, Triple("X", ox) { s: String -> ox = s }, Triple("2", o2) { s: String -> o2 = s }).forEach { (lbl, v, set) ->
                    OutlinedTextField(value = v, onValueChange = { set(it.replace(',', '.').filter { c -> c.isDigit() || c == '.' }.take(6)) },
                        label = { Text(lbl) }, singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            }
            Spacer(Modifier.height(6.dp))
            val d1 = o1.toDoubleOrNull(); val dx = ox.toDoubleOrNull(); val d2 = o2.toDoubleOrNull()
            Button(enabled = !busy && d1 != null && dx != null && d2 != null && minOf(d1, dx, d2) > 1.0, modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true; err = null
                scope.launch {
                    try {
                        val url = "${base.trimEnd('/')}/v3/predict/$league?home=${enc(home)}&away=${enc(away)}&odds_home=$d1&odds_draw=$dx&odds_away=$d2"
                        custom = withContext(Dispatchers.IO) { request(url) }.optJSONObject("value")
                    } catch (e: Exception) { err = e.message ?: "Hesaplanamadı" } finally { busy = false }
                }
            }) { Text(if (busy) "Hesaplanıyor…" else "Oranlarımla değer hesapla") }
            err?.let { Text(it, color = loss, fontSize = 12.sp) }
        }
        Spacer(Modifier.height(6.dp))
        Text("Garanti yoktur. Kaybetmeyi göze alamayacağın parayla oynama.", color = muted, fontSize = 11.sp)
    }
}

// ------------------------------------------------------------------ analysis centre

@Composable
internal fun AnalysisCenter(base: String, league: String, leagueName: String, modifier: Modifier = Modifier) {
    var tab by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(league, tab, reload) {
        data = null; error = null
        if (base.isBlank() || league !in engineLeagues) return@LaunchedEffect
        loading = true
        val path = when (tab) { 0 -> "/v3/upcoming/$league?days=10"; 1 -> "/v3/ratings/$league"; else -> "/v3/backtest/$league" }
        try { data = withContext(Dispatchers.IO) { request(base.trimEnd('/') + path, reload > 0) } }
        catch (e: Exception) { error = e.message ?: "Bağlantı kurulamadı" }
        finally { loading = false }
    }
    Column(modifier.padding(horizontal = 18.dp)) {
        Text("Analiz merkezi", fontSize = 25.sp, color = white, fontWeight = FontWeight.Bold)
        Text("$leagueName • Dixon-Coles modeli", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("Değerli maçlar", "Güç tablosu", "Model karnesi").forEachIndexed { i, l ->
                FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(l) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = mint, selectedLabelColor = bg))
            }
        }
        Spacer(Modifier.height(10.dp))
        when {
            league !in engineLeagues -> MessageCard("Bu lig desteklenmiyor", "Yeni tahmin motoru şu ligleri kapsar: Süper Lig, Bundesliga, 2. Bundesliga, Premier League, La Liga, Serie A, Ligue 1. Maçlar ekranından lig değiştirebilirsin.")
            loading -> Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(22.dp)); Spacer(Modifier.width(10.dp)); Text(if (tab == 2) "Geçmiş sezonlar test ediliyor, bu bir dakika sürebilir…" else "Yükleniyor…", color = white) }
            error != null -> { MessageCard("Veri alınamadı", "$error. Sunucu uyuyorsa ilk istek 30-60 saniye sürebilir."); TextButton(onClick = { reload++ }) { Text("Tekrar dene", color = mint) } }
            data != null -> when (tab) { 0 -> UpcomingList(data!!); 1 -> RatingsList(data!!); else -> ReportCard(data!!) }
        }
    }
}

@Composable
private fun UpcomingList(j: JSONObject) {
    val arr = j.optJSONArray("matches")
    val items = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
    val picks = items.count { it.optJSONObject("value")?.optJSONObject("recommendation") != null }
    Text(if (j.optBoolean("odds_available")) "$picks değerli seçim • ${items.size} maç" else "${items.size} maç • Sunucuda oran yok, değer için maç detayında oranları girebilirsin",
        color = white, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    Spacer(Modifier.height(8.dp))
    if (items.isEmpty()) { MessageCard("Yaklaşan maç yok", "Önümüzdeki 10 günde maç bulunamadı."); return }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        items(items.sortedByDescending { it.optJSONObject("value")?.optJSONObject("recommendation")?.optDouble("expected_value") ?: -9.0 }) { m ->
            val p = m.optJSONObject("probabilities") ?: JSONObject()
            val rec = m.optJSONObject("value")?.optJSONObject("recommendation")
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = surface),
                border = if (rec != null) androidx.compose.foundation.BorderStroke(1.dp, win) else null) {
                Column(Modifier.padding(14.dp)) {
                    Text(local(m.optString("utc_date").replace("+00:00", "Z")), color = mint, fontSize = 11.sp)
                    Text("${m.optString("home")} – ${m.optString("away")}", color = white, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("1 ${percentage(p.optDouble("home"))}", color = mint, fontSize = 12.sp)
                        Text("X ${percentage(p.optDouble("draw"))}", color = muted, fontSize = 12.sp)
                        Text("2 ${percentage(p.optDouble("away"))}", color = purple, fontSize = 12.sp)
                        Text("Ü2.5 ${percentage(p.optDouble("over25"))}", color = white, fontSize = 12.sp)
                    }
                    if (rec != null) Text("✔ Değerli: ${rec.optString("outcome")} @ ${f2(rec.optDouble("odds"))} (${signedPct(rec.optDouble("expected_value"))})", color = win, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun RatingsList(j: JSONObject) {
    val arr = j.optJSONArray("teams")
    val teams = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
    Text("Hücum > 1: ortalamadan fazla gol atar • Savunma < 1: ortalamadan az gol yer", color = muted, fontSize = 11.sp)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text("#", color = muted, fontSize = 11.sp, modifier = Modifier.width(24.dp))
        Text("Takım", color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text("Hücum", color = muted, fontSize = 11.sp, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
        Text("Savunma", color = muted, fontSize = 11.sp, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        items(teams.withIndex().toList()) { (i, t) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", color = muted, fontSize = 12.sp, modifier = Modifier.width(24.dp))
                Text(t.optString("team"), color = white, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val at = t.optDouble("attack"); val de = t.optDouble("defence")
                Text(f2(at), color = if (at >= 1) win else loss, fontSize = 13.sp, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
                Text(f2(de), color = if (de <= 1) win else loss, fontSize = 13.sp, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
            }
            HorizontalDivider(color = surface2)
        }
    }
}

@Composable
private fun ReportCard(j: JSONObject) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val model = j.optJSONObject("model"); val base = j.optJSONObject("baseline_frequencies")
        val period = j.optJSONObject("period")
        Panel {
            Text("GERİYE DÖNÜK TEST", color = mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("${j.optInt("evaluated_matches")} maç • ${period?.optString("from") ?: ""} → ${period?.optString("to") ?: ""}", color = white, fontSize = 13.sp)
            Text("Her maç yalnızca o güne kadarki verilerle tahmin edildi.", color = muted, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))
            if (model != null && base != null) {
                StatLine("İsabet (1X2)", percentage(model.optDouble("accuracy")), "saf istatistik ${percentage(base.optDouble("accuracy"))}")
                StatLine("Log-loss (düşük iyi)", f2(model.optDouble("log_loss")), "saf istatistik ${f2(base.optDouble("log_loss"))}")
            }
            j.optJSONObject("over25")?.let { StatLine("2.5 Alt/Üst isabeti", percentage(it.optDouble("accuracy")), "") }
            Text("Kaynak: ${j.optString("data_source")}", color = muted, fontSize = 11.sp)
        }
        val mc = j.optJSONObject("market_comparison")
        Panel {
            Text("MODEL vs BAHİS ŞİRKETİ", color = mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (mc == null) Text("Bu veri kaynağında oran yok, karşılaştırma yapılamadı.", color = muted, fontSize = 13.sp)
            else {
                val m = mc.optJSONObject("model"); val k = mc.optJSONObject("market")
                StatLine("Model log-loss", f2(m?.optDouble("log_loss") ?: Double.NaN), "")
                StatLine("Piyasa log-loss", f2(k?.optDouble("log_loss") ?: Double.NaN), "")
                val better = (m?.optDouble("log_loss") ?: 9.0) < (k?.optDouble("log_loss") ?: 0.0)
                Text(if (better) "Model piyasadan daha isabetli olasılık verdi." else "Piyasa modelden daha isabetli. Bu normaldir; değer yalnızca seçili maçlarda aranır.",
                    color = if (better) win else drawC, fontSize = 12.sp)
            }
        }
        val vb = j.optJSONObject("value_betting")
        if (vb != null && vb.optInt("bets") > 0) Panel {
            Text("DEĞERLİ BAHİS SİMÜLASYONU", color = mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            val roi = vb.optDouble("roi")
            StatLine("Bahis sayısı", vb.optInt("bets").toString(), "isabet ${percentage(vb.optDouble("win_rate"))}")
            StatLine("Kâr", "${f2(vb.optDouble("profit_units"))} birim", "ort. oran ${f2(vb.optDouble("avg_odds"))}")
            StatLine("Getiri (ROI)", signedPct(roi), vb.optJSONArray("roi_95ci")?.let { "aralık ${signedPct(it.optDouble(0))} / ${signedPct(it.optDouble(1))}" } ?: "")
            if (!vb.isNull("closing_line_value")) StatLine("Kapanış oranı farkı", signedPct(vb.optDouble("closing_line_value")), "")
            Text(vb.optString("note"), color = muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun StatLine(label: String, value: String, sub: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = white, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            Text(value, color = mint, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (sub.isNotBlank()) Text(sub, color = muted, fontSize = 10.sp)
        }
    }
}
