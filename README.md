# bir-android

Çizeylem'in Android SDK'sı: olay toplama, oturum, dayanıklı kuyruk ve rıza yönetimi.
**Üçüncü taraf bağımlılığı yoktur** (çekirdek AAR ~105 KB), `minSdk 21`, Kotlin ve Java'dan çağrılabilir.

İki modül:

| Modül | İş |
|---|---|
| `bir-android` | Çekirdek: `track`, `identify`, kullanıcı özellikleri, oturum, kuyruk, rıza, deep link |
| `bir-android-attribution` | Attribution (isteğe bağlı): Play/Meta install referrer, `install_source`, GAID |

## Kurulum (Gradle)

Paketler Maven Central'dadır. Gereksinim: `minSdk 21` veya üstü.

`settings.gradle.kts` (yeni projelerde zaten vardır):

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
```

Uygulama modülünün `build.gradle.kts`'i:

```kotlin
dependencies {
    implementation("com.cizeylem:bir-android:0.1.0")
    // İsteğe bağlı: attribution. Çekirdeğe bağımlıdır, tek başına kullanılmaz; ikisi aynı sürümle eklenir.
    implementation("com.cizeylem:bir-android-attribution:0.1.0")
}
```

Güncel sürüm: [Maven Central](https://central.sonatype.com/artifact/com.cizeylem/bir-android) ve
[GitHub Releases](https://github.com/cizeylem/bir-android/releases) (`android-v<sürüm>` tag'leri).

## En küçük kurulum

`Application.onCreate` içinde, ilk Activity başlamadan **önce**:

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Cizeylem.initialize(this, Configuration("ck_w_..."))
        // Rıza varsayılan olarak KAPALIDIR: bu çağrı yapılmadan hiçbir şey toplanmaz ve
        // diskte hiçbir iz bırakılmaz. Değeri kendi rıza ekranınızdan getirin.
        Cizeylem.setConsent(Consent(analytics = true))
    }
}
```

```kotlin
Cizeylem.track("sepete_eklendi", mapOf("urun_id" to "42"))
Cizeylem.identify("kullanici-123")
```

Java'dan aynısı: `Cizeylem.initialize(this, new Configuration("ck_w_..."));`

Attribution modülü eklendiyse, `Cizeylem.initialize`'dan **sonra** `Attribution.initialize(this)`
(Meta install referrer için `Attribution.initialize(this, "<Facebook App ID>")`); ayrıntı:
[`bir-android-attribution/README.md`](bir-android-attribution/README.md).

Tüm çağrılar çağıran thread'de **anında** döner; disk, Binder ve ağ işi SDK'nın kendi thread'ine
gider. `initialize` çağrılmadan yapılan çağrılar sessizce yok sayılır — analitik, uygulamanızı
çökertmenin gerekçesi olamaz. **Push hariç:** `setPushToken` ve `handlePushOpen`, analitiği geç (rıza
ekranı, splash sonrası) başlatan uygulamada `initialize`'dan önce gelebilir; SDK belirtecin en sonuncusunu
ve ilk 8 geçerli dokunmayı tutar, `initialize` sonrası iletir. Rıza yine uygulanır: belirteç rıza gelene dek
yalnız bellekte bekler (diske yazılmaz, gönderilmez), açık bir ret onu atar; rıza yokken yapılmış dokunma
yazılmaz. Yani bu iki çağrıyı başlatma sırasını düşünmeden doğrudan yapabilirsiniz.

## `INTERNET` izni

Kütüphanenin manifest'inde `android.permission.INTERNET` bildirilir ve manifest birleştirmeyle
uygulamanıza geçer; ayrıca bir şey yapmanız gerekmez. Normal izindir: kurulumda verilir, kullanıcıya
sorulmaz, Play Console'da beyan gerektirmez.

Attribution modülü GAID istiyorsa **ana uygulamanızın** manifest'ine
`com.google.android.gms.permission.AD_ID` eklemeniz gerekir; nedeni ve sonuçları için
[`bir-android-attribution/README.md`](bir-android-attribution/README.md).

## Rıza modeli

Rıza üç anahtarlıdır ve üçü de **varsayılan kapalıdır**: `Consent(analytics, attribution, adSharing)`.
Kalıcı kimliği (`device_id`), kuyruğu ve diskteki her izi açan tek anahtar `analytics`'tir; `attribution`
onun üstüne eklenen kademedir ve tek başına kimlikli gönderimi açmaz; `adSharing` yalnız GAID kapısıdır.
Rıza yokken attribution sinyalleri kimliksiz uca (`POST /v1/attribution/anon`) gider — gövdede
`device_id`, `user_id`, `distinct_id` ve `gaid` **bulunmaz**. `setConsent` ile `analytics` geri alınınca
kuyruk, `device_id` ve kullanıcı kimliği diskten silinir.

## Bildirime dokunma (`$push_opened` + deep link)

Sunucu her görünür bildirimin FCM `data`'sına `push_run_id` (ondalık dizge), açılacak sayfa varsa
`deep_link` koyar. Kullanıcı bildirime dokunduğunda açılan Activity'de bir kez çağırın; SDK **iki iş**
yapar ve biri ötekini bekletmez:

1. **Ölçüm.** `push_run_id` geçerliyse `$push_opened` olayı `{run_id}` ile gider (dokunma başına bir
   olay; görünme/ulaşma değil). Yok, sayı değil ya da 1'den küçükse olay gitmez. Rıza yoksa yazılmaz.
2. **Sayfa.** `deep_link` varsa uygulamanın yönlendirmesine verilir — bu **rızaya bağlı değildir**:
   kullanıcı bir sayfa açmak için dokundu, analitik rızası o sayfayı açmanın koşulu olamaz.

`initialize` öncesi çağrı kaybolmaz: ilk 8 geçerli dokunma tutulur ve SDK başlayınca işlenir
(tamponlanan dokunmanın deep link'i de o anda yönlendirilir).

```kotlin
class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // Application.onCreate'te Cizeylem.initialize(...) çağrılmış olmalı
        Cizeylem.handlePushOpen(intent)          // soğuk açılış
    }
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        Cizeylem.handlePushOpen(i)               // uygulama açıkken dokunma
    }
}
// Intent kullanmıyorsanız (ön planda gösterilen bildirim):
// Cizeylem.handlePushOpen(mapOf("push_run_id" to "4172", "deep_link" to "uygulamam://kampanya/42"))
```

Deep link nereye gider? `Configuration(pushOpenHandler = PushOpenHandler { link -> router.go(link) })`
verdiyseniz **ana thread'de** ona; vermediyseniz SDK `ACTION_VIEW` intent'ini **kendi paketinize**
sabitleyip (`setPackage`) başlatır, yani link uygulamanızın kendi intent filtrelerine düşer ve başka
bir uygulamaya (tarayıcı dâhil) asla açılmaz. Manifest'te karşılayan filtre yoksa hiçbir şey olmaz.
Şemasız linkler ve `javascript:`, `file:`, `content:`, `intent:`, `data:`, `about:`, `jar:` şemaları
yönlendirilmez. Yükten yalnız `push_run_id`, `deep_link` ve `silent` sözleşmenin parçasıdır; sunucunun
sessiz yoklaması (`silent` = `"1"`) hiçbir şey tetiklemez.

SDK `cz_deep_link_opened` YAZMAZ: o olay sizin kendi deep link işleyicinizden (`handleDeepLink`)
gelir — ikisini birden yazmak aynı açılışı çift sayardı.

`handlePushOpen(intent)` yapılan işi Intent üzerinde işaretler: olay kuyruğa girdiyse biri, link
yönlendirildiyse öteki (iki ayrı extra). Ekran dönmesinde `onCreate` yeniden çalışıp aynı Intent nesnesi
verilse bile ikinci olay yazılmaz ve sayfa ikinci kez açılmaz (uygulamanın kendi extras'ı ve `deep_link`
silinmez). initialize öncesi ya da rızasız çağrı olay işaretini koymaz; rıza sonradan verilip aynı Intent
yeniden verilirse açılma yazılır — ama sayfa, zaten açılmışsa tekrar açılmaz. Tekilleştirme yalnız aynı süreçte aynı Intent nesnesi içindir:
Activity ya da süreç yeniden kurulursa ya da Intent kopyalanırsa (trampoline Activity) olay bir kez daha
yazılabilir. `Map` imzası tekilleştirmez: her çağrı ayrı açılma sayılır.

## Genel API

`Cizeylem.initialize` · `track` · `identify` · `setUserProperties` · `setUserPropertiesOnce` ·
`addUserProperties` · `unsetUserProperties` · `sendUserProperties` · `setConsent` · `setOptOut` ·
`handleDeepLink` · `setPushToken` · `handlePushOpen` · `flush` · `reset` · `getDistinctId` · `stats`
— ve `Configuration`, `Consent`, `Stats`, `Logger`, `PushOpenHandler`.
Attribution modülünde tek giriş: `Attribution.initialize(app, facebookAppId?)`.

> `Cizeylem` üzerindeki `withConsent` / `sendIdentified` / `sendAnonymous` üyeleri attribution modülünün
> iç kapısıdır; genel API'nin parçası **değildir** ve uyarısız değişebilir. Çağırmayın.

## Belgeler

- [`docs/SPEC.md`](docs/SPEC.md) — şartname (ne yapılacak)
- [`docs/AS-BUILT.md`](docs/AS-BUILT.md) — as-built: ölçümler, protokol icatları, bilinçli kararlar
- [`docs/RELEASE.md`](docs/RELEASE.md) — yayın akışı (Maven Central)
- [`bir-android-attribution/README.md`](bir-android-attribution/README.md) — attribution entegrasyonu

Lisans: [`LICENSE`](LICENSE).
