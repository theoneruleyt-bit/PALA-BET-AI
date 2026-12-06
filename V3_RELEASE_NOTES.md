# PALA AI SCORE V3.0.0 — Yeni tahmin motoru

## Ne değişti
- **Dixon-Coles modeli** (`backend/app/dixon_coles.py`): her takıma ayrı hücum/savunma gücü,
  rakip gücüne göre düzeltme, lig ev sahibi avantajı, zaman ağırlığı (yarılanma ~240 gün),
  beraberlik (düşük skor) düzeltmesi, yeni çıkan takımlar için ortalamanın altı başlangıç.
- **Çok sezonluk veri** (`backend/app/history.py`): son 4 sezon. Öncelikli kaynak football-data.co.uk
  (sonuçlar + şut/korner/kart + bahis oranları, kapanış oranları dahil). Erişilemezse
  FixtureDownload (Süper Lig, EPL, La Liga, Serie A, Ligue 1) veya OpenLigaDB (Bundesliga) kullanılır.
- **Value bet analizi** (`backend/app/value.py`): model olasılığı ile marjı çıkarılmış piyasa olasılığı
  karşılaştırılır. Beklenen değer > %5 ise önerilir, pay çeyrek-Kelly ve en fazla %2.
- **Dürüst geriye dönük test** (`backend/app/backtest.py`): her maç yalnızca o güne kadarki verilerle
  tahmin edilir. Model; saf istatistik ve (oran varsa) bahis şirketiyle karşılaştırılır, value-bet ROI'si,
  güven aralığı ve kapanış oranı farkı (CLV) raporlanır.
- `/research/{lig}/{id}` artık yeni motoru kullanıyor (TR1, BL1, BL2, PLFREE, LALIGA). Yanıt yapısı aynı, Android uygulaması değişiklik gerektirmez.
  Ek alanlar: `value`, `model`, `analysis.form`, `analysis.confidence`, `markets.btts`.
- `/validation/{lig}` yeni geriye dönük testi döndürür.

## Yeni uçlar
- `GET /v3/leagues`
- `GET /v3/upcoming/{lig}?days=10`: yaklaşan maçlar, tahminler, oran varsa value işaretleri
- `GET /v3/predict/{lig}?home=..&away=..&odds_home=..&odds_draw=..&odds_away=..`: kendi kuponundaki oranları gir, value kontrolü al
- `GET /v3/ratings/{lig}`: takım güç tablosu
- `GET /v3/backtest/{lig}?seasons=2`

## Ölçülen sonuçlar (aynı maçlar, 2023/24'ten bugüne, yalnızca geçmiş veriyle)
| Lig | Yeni model log-loss | Eski model log-loss | Yeni isabet | Eski isabet |
|---|---|---|---|---|
| Süper Lig (951 maç) | 0.973 | 1.009 | %53.8 | %53.3 |
| Bundesliga (846 maç) | 1.000 | 1.024 | %51.8 | %51.2 |

Log-loss düşük = olasılıklar daha doğru. Bahis için önemli olan isabet değil, olasılık doğruluğudur.

## Bilinen sınırlar
- football-data.co.uk Türkiye'den erişime kapalı görünüyor. Bu yüzden oranlı veri yolu yalnızca örnek CSV ile test edildi.
  Sunucu (Render) yurt dışında olduğu için orada çalışması beklenir, `/v3/backtest/TR1` çıktısındaki `data_source` ile doğrulayın.
- Oran yoksa value analizi yapılamaz (`value.status = no_odds`). `/v3/predict` ile oranları elle girebilirsiniz.
- Sakatlık, kadro, xG verisi henüz yok.
- Android tarafında yeni alanları gösteren ekranlar henüz yok.

## Android (3.0.0, versionCode 14)
- Maç detayı → Özet: **Model görüşü** (beklenen gol, son 5 maç formu, veri güveni) ve
  **Değer analizi** paneli (model / piyasa / oran / beklenen değer tablosu, değerli seçim ve önerilen miktar).
  Sunucuda oran yoksa kuponundaki 1-X-2 oranlarını girip "Oranlarımla değer hesapla" ile kontrol edebilirsin.
- Alt menü → **Analiz merkezi**: Değerli maçlar (önümüzdeki 10 gün), Güç tablosu, Model karnesi (geriye dönük test).
- Yeni ekranlar `V3Screens.kt` dosyasında. `MainActivity.kt` yalnızca bağlantı için değişti.
- Uzun süren model karnesi isteği için okuma süresi 120 sn.
- APK bu ortamda derlendi (Gradle 8.9, AGP 8.7.3). Emülatörde/cihazda henüz denenmedi.
- Yeni ekranlar yeni sunucu sürümünü gerektirir. Sunucu güncellenmeden eski verilerle çalışır,
  değer analizi ve Analiz merkezi boş kalır.
