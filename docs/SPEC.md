# bir-android — SDK sözleşmesi

Kotlin analitik SDK'sının davranış sözleşmesi: telefon, Android TV, Fire TV. Sunucu sözleşmesi
`cizeylem-1/docs/PROTOCOL.md`. iOS eşi `bir-ios/docs/SPEC.md`.

## 1. Paketler

| Maven koordinatı | İçerik |
|---|---|
| `com.cizeylem:bir-android` | Çekirdek: kuyruk, taşıma, kimlik, oturum, rıza, context, yaşam döngüsü |
| `com.cizeylem:bir-android-attribution` | Opt-in: Play referrer (AIDL), Meta referrer, GAID, mağaza kaynağı |

- Sıfır üçüncü taraf bağımlılık (çekirdekte yalnız Kotlin stdlib + Android SDK).
- Çekirdek AAR ≤ 150 KB (`scripts/measure-aar.sh`; CI ve yayın kapısı).
- `minSdk 21`, `compileSdk 36` (test `targetSdk 36`), Java 8 bytecode. Desugaring kapalı: API 21'de olmayan sınıf
  kullanılmaz, üst API çağrıları sürüm denetimiyle sarılır.
- Java'dan çağrılabilir API (`@JvmStatic`, `@JvmOverloads`).
- R8 consumer rules paket içinde.

## 2. Protokol (PROTOCOL.md v1)

- `POST {endpoint}/v1/batch`, `Authorization: Bearer ck_w_…`, `Content-Encoding: gzip`.
- Varsayılan endpoint `https://in.cizeylem.com`.
- Gövde: `{sent_at, events:[{event, distinct_id, time, insert_id, session_id, props?,
  $set?, $set_once?, $unset?, $add?, context}]}`.
- `insert_id` retry'da **değişmez** (dedup anahtarı).
- Batch sınırı: 500 event / 1 MB sıkıştırılmış.
- Yanıtlar: `200` sil · `400` at, retry etme · `401`/`403` SDK'yı durdur ·
  `413` batch'i böl · `429` `Retry-After` kadar bekle · `5xx` backoff.
- `$identify`: `distinct_id` (eski anonim) + `user_id`; sonrası `distinct_id = user_id`.
- `reset()`: yeni anonim UUID, sunucuya çağrı yok.

## 3. Davranış (telefon ve TV'de aynı)

| Konu | Karar |
|---|---|
| Kurulum | `init("ck_w_…")` tek satır; varsayılan `https://in.cizeylem.com` |
| Kuyruk | Dosya (SQLite değil), `.tmp` → atomik rename; ≤ 1.000 event / 5 MB; dolunca en eski düşer |
| Flush | 30 event · 30 sn · arka plana geçiş |
| Retry | 1 / 8 / 32 / 128 / 300 sn, jitter; 5xx'te asla düşürme; 413 böl; 401 dur; 429 `Retry-After`, yoksa 30 sn |
| device_id | Rastgele UUID v4, `noBackupFilesDir`. Yeniden kurulum = yeni id |
| Oturum | `session_id` = oturum başlangıcının epoch ms'i (string); 30 dk hareketsizlik → yeni oturum |
| Yaşam döngüsü | `cz_app_installed{existing_install}` · `cz_app_updated` · `cz_app_opened` · `cz_app_backgrounded` |
| Deep link | `handleDeepLink(url)` → `cz_deep_link_opened`; yalnız `utm_*` + `click_id` + Meta `campaign_ids` |
| Rıza | `setConsent(analytics, attribution, adSharing)`; **üçü de varsayılan kapalı**; `setOptOut` geriye uyumlu |
| Amplitude devralma | **Salt okuma**; geçersiz değer listesi; `$set_once {migrated_from}` |
| Eşzamanlılık | `track()` yalnız kuyruğa; Binder/disk **asla** çağıran thread'de |

## 4. Context alanları

Mevcut (PROTOCOL §2): `platform`, `app_version`, `os_name`, `os_version`, `device_model`,
`device_type`, `locale`, `timezone`, `screen_width`, `screen_height`.

Mobil ek alanlar:

| Alan | Değer kümesi |
|---|---|
| `lib` | `bir-android` |
| `lib_version` | semver |
| `app_build` | `versionCode`, metin olarak (`"55"`; sunucu sayı kabul etmez) |
| `device_manufacturer` | ham `Build.MANUFACTURER` |
| `network_type` | `wifi` · `cellular` · `ethernet` · `offline` · `other` |
| `install_source` | `play` · `galaxy_store` · `appgallery` · `amazon` · `xiaomi` · `sideload` · `dev` · `test_lab` · `other` · `unknown` |
| `app_state` | `foreground` · `background` |
| `platform` | `android` · `android_tv` · `fire_tv` (çalışma anında tespit) |
| `device_type` | `mobile` · `tablet` · `tv` |
| `consent_scope` | verilen rıza anahtarları |

TV tespiti: Android TV = `FEATURE_LEANBACK` / `uiMode == TELEVISION`;
Fire TV = `amazon.hardware.fire_tv` (model öneki güvenilmez).
Aynı APK telefonda `android`, TV'de `android_tv` yazar.

## 5. Rıza modeli

`setConsent(analytics, attribution, adSharing)` — üçü varsayılan `false`, kalıcı, geri alınabilir.

| Durum | SDK davranışı |
|---|---|
| Rıza yok | Kalıcı kimlik **yazmaz**, event **göndermez**. Yalnız: referrer'ı kimliksiz `/v1/attribution/anon`'a |
| `analytics` | Normal analitik |
| `+ attribution` | Referrer/token `device_id` ile |
| `+ adSharing` | GAID okunur (ayrıca `AD_ID` izni + sınırsız kimlik şartı) |

İlke: **parmak izi (IP+UA eşleşmesi) hiçbir yerde yazılmaz.**

## 6. Kimlik ve Amplitude devralma

device_id = rastgele UUID v4, `getNoBackupFilesDir()/cizeylem/device_id` (AtomicFile).
SharedPreferences **kullanılmaz**: Auto Backup kimliği yeni cihaza kopyalar.

Devralma sırası (salt okuma, ilk bulan kazanır):
1. Açık `Configuration(deviceId = …)`
2. Kendi depomuz
3. Amplitude-Kotlin `app_amplitude/<paket>/<instance>/analytics/identity.properties`
4. Eski SQLite `databases/com.amplitude.api`, tablo `store`, anahtar `device_id`
5. Eski SharedPreferences `com.amplitude.api.<paket>` / `com.amplitude.api.deviceId`
6. Yeni UUID

Geçersiz değerler elenir (büyük/küçük harf fark etmez): `""`, `9774d56d682e549c`, `unknown`, `000000000000000`,
`android`, `deface`, sıfır-UUID; sonu `S` ile biten eski Amplitude-Android kimlikleri de alınmaz.
Devralma olduysa `$set_once {migrated_from}` + `cz_app_installed{existing_install: true}`.
Amplitude'un `optOut` değeri korunur. Amplitude kaydı **silinmez/değiştirilmez**.

## 7. Attribution modülü

| Sinyal | Kural |
|---|---|
| Play Install Referrer | AIDL doğrudan (kütüphanesiz); ilk açılışta bir kez; tüm alanlar (`*_server_seconds` dahil); Play yoksa sessiz geç |
| Meta Install Referrer | `<queries>` katana/instagram/lite; content provider; **ham değer** (şifre çözme sunucuda). FB ≥428, IG ≥296, Lite ≥411 |
| GAID | Yalnız `adSharing` + `AD_ID` izni + sınırsız kimlik; sıfırlı id gönderilmez |
| Mağaza kaynağı | `getInstallSourceInfo()` → `install_source` |

Rıza yoksa kimliksiz `POST /v1/attribution/anon` (gövdede `device_id`/`user_id` **yok**).

### 7.1 Rıza ve yol

| Rıza | Yol |
|---|---|
| `analytics` **ve** `attribution` | `cz_attribution` event'i, normal kuyruk, `POST /v1/batch`; alanlar `props`'ta |
| Diğer her durum | `POST /v1/attribution/anon`; düz JSON nesnesi: `sent_at` (ms) + ham alanlar |

GAID yalnız kimlikli yolda toplanır (`adSharing` + `AD_ID` izni + sınırsız kimlik). Kimliksiz gövdeden `device_id`,
`user_id`, `distinct_id`, `gaid` ayrıca süzülür (`EventJson.IDENTITY_KEYS`). Başlıklar iki uçta da aynı:
`Content-Type: application/json`, `Content-Encoding: gzip`, `Authorization: Bearer <writeKey>`.

### 7.2 Alan adları

Play ve Meta ikisi de `install_referrer` kullandığı için önekle ayrılır; değerler ham taşınır.

| Kaynak | Anahtarlar |
|---|---|
| Play Install Referrer | `play_` + Play yanıtının anahtarları (`play_install_referrer`, `play_referrer_click_timestamp_seconds`, `play_install_begin_timestamp_seconds`, `*_server_seconds`, `play_google_play_instant`, `play_install_version`) |
| Meta Install Referrer | `meta_` + Meta yanıtının anahtarları (`meta_install_referrer`, `meta_is_ct`, `meta_actual_timestamp`) |
| Mağaza kaynağı | `install_source` |
| Reklam kimliği | `gaid` |

Okunamayan alan gövdeye hiç yazılmaz (null gönderilmez).

### 7.3 Tekrar gönderim

Sinyalin "okundu" işareti yalnız kalıcı devirden sonra yazılır: kimlikli yolda kuyruğa yazılınca, kimliksiz yolda
sunucudan 2xx gelince. Başka her sonuçta sinyal bir sonraki açılışta yeniden gönderilir; kimliksiz uçta tekilleştirme
anahtarı yoktur, sunucu ham referrer'ı tekilleştirir.

İşaret dosyası `<noBackupDir>/cizeylem/attr_state`: sinyal başına tek boolean, kimlik ya da zaman taşımaz. Rızasız
da yazılır (çekirdeğin "rızasız kalıcı iz yok" kuralının tek istisnası) ve rıza geri alınınca silinmez; yazılmasa
aynı kimliksiz sinyal her açılışta yeniden giderdi.

### 7.4 Wire protokolü (kütüphanesiz)

- Play: descriptor `com.google.android.finsky.externalreferrer.IGetInstallReferrerService`, action
  `com.google.android.finsky.BIND_GET_INSTALL_REFERRER_SERVICE`, component
  `com.android.vending/com.google.android.finsky.externalreferrer.GetInstallReferrerService`, transaction 1
  (`PlayReferrer.kt`). `.aidl` kullanılmaz: `installreferrer` AAR'ıyla "Duplicate class" verirdi.
- GAID: action `com.google.android.gms.ads.identifier.service.START`, `setPackage("com.google.android.gms")`,
  descriptor `com.google.android.gms.ads.identifier.internal.IAdvertisingIdService`, kod 1 `getId`, kod 2
  `isLimitAdTrackingEnabled` (`AdvertisingId.kt`). Sıfır kimlik gönderilmez.
- `AD_ID` izni modül manifest'inde **yok**: ana uygulama ekler (`bir-android-attribution/README.md`).
