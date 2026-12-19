# Konumlu Hatırlatıcı

Hatırlatmaları saate değil **yere** bağlayan Android uygulaması. Kullanıcı "Markete uğrayınca süt al" yazar, **EVREN** cümleden görev/yer/gün bilgisini JSON olarak çıkarır, uygulama geofence kurar; kullanıcı o yere vardığında telefonun sensörlerine göre ortama uygun bildirim gelir.

Kotlin · Jetpack Compose · Room · Play Services Geofencing · SensorManager · Retrofit · WorkManager · FastAPI proxy

---

## 1. Kurulum

### Proxy (EVREN anahtarı burada durur)

```bash
cd proxy
cp .env.example .env          # EVREN_BASE_URL, EVREN_API_KEY, EVREN_MODEL, APP_TOKEN doldur
docker compose up -d --build  # http://localhost:8080/health
```

EVREN anahtarı henüz yoksa `.env` içinde `MOCK=1` yapın: proxy kural tabanlı sahte JSON döndürür, uygulamanın geri kalanı aynen çalışır. Model adı ve taban adres EVREN panelinden alınır (OpenAI uyumlu `/v1/chat/completions` ucu kullanılır).

Docker olmadan: `pip install -r requirements.txt && uvicorn main:app --host 0.0.0.0 --port 8080`

### Android

1. Klasörü Android Studio ile açın (Gradle eşitlemesi bağımlılıkları indirir).
2. `local.properties.example` içindeki iki satırı `local.properties` dosyasına ekleyin:
   - `EVREN_PROXY_URL` — emülatörde `http://10.0.2.2:8080/`, gerçek telefonda bilgisayarın yerel IP'si (`http://192.168.x.x:8080/`, telefon ve bilgisayar aynı Wi-Fi'da olmalı, Windows Güvenlik Duvarı 8080'e izin vermeli).
   - `EVREN_APP_TOKEN` — proxy'deki `APP_TOKEN` ile aynı.
3. Çalıştırın. İlk ekran izinleri neden istediğini açıklar. Arka plan konum için açılan sayfada **"Her zaman izin ver"** seçilmeli.
4. **Yerlerim** ekranından evinizi ve sık gittiğiniz yerleri kaydedin.

Gereksinimler: Android 10+ (minSdk 29), Google Play Hizmetleri olan cihaz/emülatör.

---

## 2. Rapordaki özelliklerin koddaki karşılığı

| Özellik | Dosya |
|---|---|
| Doğal dille hatırlatma (EVREN → JSON → doğrulama) | `evren/EvrenClient.kt`, `ui/CreateViewModel.kt`, `proxy/main.py` |
| Yeri koordinata çevirme (kayıtlı yer → tür → yakındaki noktalar) | `data/ReminderRepository.kt#resolve`, `location/PlaceFinder.kt` |
| Yere varınca bildirim (geofence) | `location/GeofenceManager.kt`, `location/GeofenceReceiver.kt` |
| Ortama duyarlı bildirim | `sensors/SensorContextProbe.kt`, `notify/AlertProcessor.kt`, `notify/NotificationHelper.kt` |
| Evden çıkış kontrol listesi | `GeofenceManager.registerHome`, `ui/screens/ChecklistScreen.kt` |
| Yön oku (pusula) | `sensors/CompassSensor.kt`, `ui/screens/CompassScreen.kt` |
| Sallayarak erteleme | `sensors/ShakeDetector.kt`, `notify/ReminderAlertService.kt` |
| Akıllı öneriler | `evren/SuggestionEngine.kt`, proxy `/suggest` |
| Elle oluşturma (yapay zekâ yokken) | `CreateScreen.kt#ManualForm` |
| Demo modu (sahte konum) | `location/MockLocationController.kt`, `ui/screens/DemoScreen.kt` |
| Harita + market alarmı (sürekli takip) | `tracking/PoiTracking.kt`, `ui/screens/MapScreen.kt` |
| Dil modeli ayarları (EVREN proxy / doğrudan OpenAI uyumlu API) | `evren/EvrenClient.kt`, `ui/screens/SettingsScreen.kt` |
| Wi-Fi ve baz istasyonu ile yer algılama | `sensing/Signals.kt`, `sensing/Detection.kt`, `tracking/PoiTracking.kt` |
| Yöntem karşılaştırma (GPS / Wi-Fi / baz) | `ui/screens/CompareScreen.kt` |
| Simülasyon (yön tuşlarıyla yürüyen kişi) | `ui/screens/SimScreen.kt`, `tracking/LocationPipeline.kt` |
| Sensör test ekranı | `ui/screens/SensorTestScreen.kt` |
| Yeniden başlatmada geofence'leri geri kurma | `location/BootReceiver.kt` |

### Sensörlerin karar mantığı (`SensorReading.decide()`)

| Durum | Kip | Kanal |
|---|---|---|
| Adım yok, ivmede sürekli küçük titreşim | Araçta → 3 dk ertele | — |
| Gürültü ≥ 70 dB | Yüksek | Alarm ses akışı + uzun titreşim |
| Yakınlık YAKIN ve ışık < 15 lx | Cepte | Ses + güçlü titreşim |
| Diğer | Normal | Kısa ses + kısa titreşim |

Android'de bir bildirim kanalının sesi sonradan değiştirilemediği için her kip ayrı kanaldır.

### Olay akışı

```
GPS / sahte konum ─▶ Play Services Geofencing ─▶ GeofenceReceiver
   ─▶ ReminderAlertService (ön plan, ~3 sn sensör okuma)
   ─▶ AlertProcessor: gün kontrolü, bekleme süresi, kip kararı, Room'a log
   ─▶ NotificationHelper (kanal seçimi) ─▶ 45 sn sallama dinleme ─▶ servis kapanır
```

Servis neden var: Android 9+ arka plandaki uygulamaya sensör olayı göndermez. Geofence olayı, arka plandan ön plan servisi başlatma yasağından muaftır; servis birkaç saniye sensörleri okuyup kapanır. Başlatılamazsa `FallbackAlertWorker` bildirimi sensörsüz gösterir, hatırlatma kaybolmaz.

---

## 3. Sunum (demo) adımları

### En kolay yol: Simülasyon ekranı (geliştirici seçeneği gerekmez)
Ana ekran → **Simülasyon (GPS'siz sunum)**. Haritadaki mavi kişi yön tuşlarıyla yürütülür (basılı tutunca sürekli yürür; emülatörde klavyenin ok tuşları / WASD de çalışır), haritaya dokununca oraya ışınlanır. Mavi çemberler hatırlatma hedefleri, yeşiller kayıtlı yerler, turuncular marketlerdir. Kişi bir çembere girince gerçek GPS'teki aynı kod çalışır: sensör kontrolü → ortama uygun bildirim → 45 sn sallayarak erteleme. Evin yeşil çemberinden çıkınca kontrol listesi gelir. Simülasyon açıkken gerçek GPS yok sayılır; "Simülasyonu bitir" ile normale döner.

### Geliştirici seçeneğiyle (sahte konum uygulaması)

Hazırlık: Telefonda Geliştirici seçenekleri → **Sahte konum uygulaması seç → Konumlu Hatırlatıcı**. Evi ve bir "market" yerini önceden kaydedin (ya da hatırlatma oluştururken OpenStreetMap'ten yakındaki marketler gelsin).

1. **Canlı oluşturma:** "Yeni hatırlatma" → "Cuma eczaneye uğrayınca annemin ilaçlarını al" → *EVREN ile çözümle*. Ekranda EVREN'in ham JSON'u, doğrulanmış özet ve bulunan eczaneler görünür → Kaydet.
2. **Demo modu:** sağ üstteki deney tüpü → anahtarı aç. Hedefin yanındaki **Işınlan** ya da **Yürüyerek git**. Birkaç saniye içinde bildirim gelir; Demo ekranındaki *Canlı olay akışı* sensör okumalarını ve seçilen kipi gösterir.
3. **Sallayarak erteleme:** bildirim geldikten sonra 45 sn içinde telefonu iki kez sert salla → "Ertelendi".
4. **Pusula:** bildirime dokun → ok hedefi gösterir, *Yürüyerek git* ile mesafe canlı azalır.
5. **Evden çıkış:** Demo ekranında *Evden çık* → kontrol listesi bildirimi.
6. Sahada gerçek GPS ile çekilmiş video.

**Yedek düğmesi:** Play Services bazen geofence olayını 1–2 dk geciktirebilir. Sunumda beklemek istemezseniz her hedefin yanındaki **Yedek** düğmesi aynı işleme hattını (servis → sensörler → bildirim) elle başlatır; kaynak olay akışında `demo-yedek` olarak görünür. Bunu dürüstçe "geofence gecikirse" diye anlatın.

**Gün kontrolü:** "Cuma" hatırlatması başka bir günde test edilirse bilerek atlanır (olay akışında "bugün salı, hatırlatma cuma için" yazar). Sunum günü için hatırlatmayı o günün adıyla ya da günsüz oluşturun.

---

## 4. Yer algılama yöntemleri ve karşılaştırma

| Yöntem | Nasıl çalışır | Artı | Eksi |
|---|---|---|---|
| GPS | Kayıtlı yere uzaklık (giriş: yarıçap içi, çıkış: yarıçap + 40 m) ve sistem geofence'i | En doğru | En çok pil, kapalı alanda zayıf |
| Wi-Fi | Yerin Wi-Fi ağına bağlanma/kopma + pasif tarama sonuçlarındaki tanıdık erişim noktaları | Ev/işten çıkışı saniyeler içinde yakalar | Yalnızca öğrenilmiş yerler; Wi-Fi kapalıysa karar yok |
| Baz istasyonu | Telefonun zaten dinlediği hücrelerin yerin "parmak izi" ile eşleşme oranı (pasif, GPS'siz) | Çok az pil, Wi-Fi gerekmez | Hücre kapsaması yüzlerce metre: geç ve kaba algılar |

Kullanım: Yerlerim → o yerdeyken **Sinyalleri öğren** (~20 sn) → Ayarlar'da yöntemleri aç → evden çık/gel → **Karşılaştırma** ekranında her yöntemin algılama sayısı, kaç kez ilk algıladığı ve ilk algılayana göre gecikmesi görülür. Evden çıkış alarmını hangi yöntemin çaldıracağı Ayarlar'dan seçilir ("ilk algılayan" varsayılan).

İsteğe bağlı: OpenCellID anahtarı girilirse bağlı baz istasyonunun koordinatı alınır, haritada mor çember olarak gösterilir ve GPS'e göre hata metre cinsinden hesaplanır.

Wi-Fi ile öğrenilen yerdeyken görülen baz istasyonları otomatik olarak o yerin parmak izine eklenir (kendi kendine öğrenme).

## 5. Gizlilik ve güvenlik notları

- EVREN'e yalnızca hatırlatma cümlesi, bugünün günü ve kayıtlı yer **adları** gider. Koordinat gitmez.
- Akıllı öneriler için cihazda özet çıkarılır (görev, yer adı, gün, sayı); ham geçmiş gönderilmez.
- Yakındaki yer araması OpenStreetMap Overpass API'ye yapılır; konum ~100 m'ye yuvarlanarak gönderilir. Rapordaki "koordinatlar yalnızca cihazda saklanır" cümlesine bu istisnayı ekleyin. Kayıtlı yerlerle eşleşme varsa bu istek hiç yapılmaz.
- Mikrofon yalnızca RMS → dB hesabı için okunur; örnekler bellekte döngü içinde enerjiye çevrilip atılır. Android 11+ arka planda mikrofonu susturur; bu durumda gürültü "bilinmiyor" sayılır, karar diğer sensörlerle verilir.
- Dil modeli Ayarlar'dan değiştirilebilir: EVREN proxy (anahtar sunucuda) ya da doğrudan OpenAI uyumlu API (anahtar kullanıcı tarafından girilir, yalnızca cihazda saklanır, APK'da yoktur).
- Wi-Fi/baz parmak izleri ve algılama günlüğü yalnızca cihazda (uygulama verisi) saklanır.
- API anahtarı APK'da yok. Proxy yalnızca `/parse` ve `/suggest` uçlarını açar (istem sunucuda), `X-App-Token` ister ve IP başına dakikada 30 istekle sınırlar.
- Yapay zekâ çıktısı iki kez doğrulanır: proxy'de Pydantic şeması, uygulamada `ReminderValidator`.

## 6. Bilinen sınırlar

- Araç tespiti basit bir sezgisel yöntemdir (ivme σ ve titreşim). Raporda "eşik tabanlı" diye belirtin.
- Gürültü dB değeri telefonun mikrofonuna göre kaba kalibre edilmiştir (dBFS + 90).
- Ertelenen bildirim (`setAndAllowWhileIdle`) Doze modunda birkaç dakika kayabilir.
- Android'in sınırı uygulama başına 100 geofence; hatırlatma başına en fazla 8 nokta kurulur.
