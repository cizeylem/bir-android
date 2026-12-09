# bir-android

Çizeylem **bir**'in Android SDK'sı (Kotlin): telefon, Android TV ve Fire TV uygulamalarından event toplayıp bir'in
ingest ucuna (`POST {endpoint}/v1/batch`, varsayılan `https://in.cizeylem.com`) gönderir. Opt-in attribution modülü
Play ve Meta install referrer, mağaza kaynağı ve GAID'i yollar. Sunucu `cizeylem-1`; web/RN eşi `bir-js`, iOS eşi
`bir-ios`. Dağıtım: Maven Central, `com.cizeylem:bir-android`, `com.cizeylem:bir-android-attribution`.

## Yığın

- Kotlin, Android Gradle Plugin, Gradle wrapper (`./gradlew`), JDK 17 (CI temurin).
- `minSdk 21`, `compileSdk 36`, Java 8 bytecode. Sıfır üçüncü taraf çalışma zamanı bağımlılığı.
- Test: JUnit + Robolectric (`src/test`), instrumented test (`src/androidTest`).
- Yayın: `com.vanniktech.maven.publish` ile Central Portal (`publishAndReleaseToMavenCentral`, otomatik release).

## Komutlar

Burada koşulmadı; CI'ın (`.github/workflows/ci.yml`) koştuğu komutlar:

```sh
./gradlew :bir-android:testDebugUnitTest :bir-android-attribution:testDebugUnitTest lint
./gradlew :bir-android:assembleDebugAndroidTest     # Java API yüzeyi (JavaApiTest.java derlenir)
./scripts/measure-aar.sh                            # çekirdek AAR > 150 KB ise çıkış 1
./gradlew :samples:phone:assembleDebug :samples:tv:assembleDebug
./gradlew :bir-android:connectedDebugAndroidTest    # emülatör ya da cihaz gerekir (StrictModeTest)
./gradlew publishToMavenLocal                       # yerel yayın denemesi, imzasız
```

## Klasör haritası

| Yol | Ne |
|---|---|
| `bir-android/src/main/java/com/cizeylem/bir/Cizeylem.kt` | kamuya açık yüzey: `initialize`, `track`, `identify`, kullanıcı özellikleri, `setConsent`, `setOptOut`, `handleDeepLink`, `setPushToken`, `handlePushOpen`, `flush`, `reset`, `getDistinctId`, `stats` |
| `bir-android/src/main/java/com/cizeylem/bir/Configuration.kt`, `Consent.kt`, `Stats.kt` | ayar, rıza, sayaçlar |
| `bir-android/src/main/java/com/cizeylem/bir/internal/Core.kt` | olay üretimi, rıza kapısı, attribution köprüsü |
| `.../internal/EventQueue.kt`, `Dispatcher.kt`, `Transport.kt`, `Scheduler.kt` | dosya kuyruğu, batch ve geri çekilme, gzip HTTP, SDK thread'i |
| `.../internal/AmplitudeTakeover.kt`, `DeviceIdStore.kt` | Amplitude `device_id` devralma, kimlik (`noBackupFilesDir`) |
| `.../internal/ContextProvider.kt`, `DeviceForm.kt`, `LifecycleTracker.kt` | context alanları, TV tespiti, yaşam döngüsü olayları |
| `.../internal/PushToken.kt` | FCM token ve bildirim izni durumu, `$push_opened` |
| `.../internal/EventJson.kt` | tel biçimi; kimliksiz attribution gövdesinin süzülmesi (`IDENTITY_KEYS`) |
| `bir-android-attribution/src/main/java/com/cizeylem/bir/attribution/` | `Attribution`, `PlayReferrer`, `MetaReferrer`, `AdvertisingId`, `AttributionState` |
| `bir-android/src/test`, `bir-android-attribution/src/test` | birim testler |
| `bir-android/src/androidTest` | `StrictModeTest`, `AmplitudeDbIntegrityTest`, Java API testi |
| `samples/phone`, `samples/tv` | örnek uygulamalar (yayınlanmaz) |
| `gradle.properties` | `GROUP`, `VERSION_NAME` (sürümün tek kaynağı) |
| `scripts/measure-aar.sh` | AAR boyut kapısı |

## Değişmezler

- **Sözleşme sunucuda:** `cizeylem-1/docs/PROTOCOL.md`. Alan adları `bir-ios` ile aynı (`docs/SPEC.md`).
- **Rıza yoksa iz yok:** üç rıza da varsayılan kapalı; çekirdek rızasız dizin, kuyruk, `device_id` ya da oturum
  dosyası yazmaz. Tek istisna attribution'ın `attr_state` işaret dosyası (`docs/SPEC.md` §7.3).
- **Kimliksiz uca kimlik girmez:** GAID yalnız kimlikli yolda toplanır; kimliksiz gövdeden `device_id`, `user_id`,
  `distinct_id`, `gaid` ayrıca süzülür.
- **Çağıran thread'de disk, Binder, ağ yok:** her genel çağrı hemen döner, iş SDK thread'inde.
- `AD_ID` izni kütüphane manifest'inde yok; ana uygulama ekler.
- Sır repoda yok. Yayın sırları yalnız repo secrets'ta; `publish.yml` action'ları tam commit SHA'sına sabitli.

## Kurallar

- **Belge yalnız bugünü anlatır.** Plan, başlatma, devir, prompt, rapor, araştırma, as-built, sohbet notu ve durum notu
  repoya md olarak yazılmaz; plan oturumda kalır. `docs/` yalnız kodla eşleşen sözleşme, mimari ve işletim
  başvurusudur. İş bitince değişen olgu bu dosyaya ya da ilgili `docs/` belgesine işlenir; kişi adı, tarih, karar
  kodu ve gelecek cümlesi yazılmaz. `.github/belge-denetimi.sh` bu türden adları reddeder (CI: `belge-denetimi.yml`).
- Yorum ve belge Türkçe; kamuya açık API adları İngilizce. Java'dan çağrılabilirlik (`@JvmStatic`, `@JvmOverloads`)
  korunur; `JavaApiTest.java` derlenemezse CI kırmızı.
- Test, sınanan sınıfın modülünde `src/test/java/com/cizeylem/bir/...` altına (`<Sınıf>Test.kt`).
- Lint baseline'ı ve global kural kapatma yok; bastırma yalnız ilgili fonksiyonda `@SuppressLint`.
- İki modül aynı sürümle çıkar; sürüm yalnız `gradle.properties` `VERSION_NAME`'den (`LibVersionTest` kilitler).

## Dal ve push

- Çalışma `main`'de; `origin` = `cizeylem/bir-android` (public). `dev` = `cizeylem/bir-android-dev`: public
  öncesi eski geçmiş, ortak atası yok, artık kullanılmaz. Commit ve push yalnız kullanıcı isteyince.
- Her push ve PR → `ci.yml` (test, lint, Java API derlemesi, AAR kapısı, örnekler).
- `android-v<VERSION_NAME>` tag push'u → `publish.yml`: tag == `VERSION_NAME`, sırlar dolu, testler ve AAR kapısı,
  sonra `publishAndReleaseToMavenCentral`; Central'da yayınlanınca GitHub Release açılır. Ayrıntı `docs/RELEASE.md`.

## Tuzaklar

- `Cizeylem.initialize` çağrılmadan yapılan çağrılar sessizce yok sayılır; `Attribution.initialize` ondan sonra
  çağrılmazsa hiçbir şey yapmaz.
- `Cizeylem`'in `withConsent` / `sendIdentified` / `sendAnonymous` üyeleri attribution modülünün iç kapısıdır
  (`AttributionSink`); genel API sayılmaz.
- `setConsent` ile `analytics` geri alınınca kuyruk, `device_id` ve kullanıcı kimliği silinir; `attr_state` kalır.
- Android TV ve Fire TV mobil sınırlarını kullanır (1.000 event, 30'da flush); platform çalışma anında tespit edilir.
- Desugaring kapalı: API 21'de olmayan sınıf kullanılmaz, üst API çağrıları sürüm denetimiyle sarılır.
- Central'a çıkan sürüm silinemez; düzeltme yeni PATCH sürümüdür.
- `StrictModeTest` yalnız çağıran thread'i ve `VmPolicy` kategorilerini denetler; SDK thread'indeki disk ve ağ işini
  kapsamaz.

## Daha fazlası

- `docs/SPEC.md`: SDK sözleşmesi (protokol, davranış, context, rıza, kimlik, attribution tel biçimi).
- `docs/RELEASE.md`: sürüm, tag, sırlar, yayın öncesi kontrol, yerel yayın denemesi.
- `README.md`, `bir-android-attribution/README.md`: kullanıcıya kurulum ve kullanım.
