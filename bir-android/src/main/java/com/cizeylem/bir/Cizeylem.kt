package com.cizeylem.bir

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cizeylem.bir.internal.Core
import com.cizeylem.bir.internal.PushOpen
import com.cizeylem.bir.internal.ThreadScheduler
import java.util.UUID

/**
 * SDK'nın tek genel giriş noktası (SPEC §3 "Kurulum"). Durum tutmaz; her çağrıyı o anki çekirdeğe iletir.
 *
 * Tüm çağrılar çağıran thread'de ANINDA döner: disk, Binder ve ağ işinin tamamı SDK'nın tek thread'ine
 * post edilir (SPEC §3 "Eşzamanlılık"). `initialize` çağrılmadan yapılan çağrılar sessizce yok sayılır —
 * analitik, ana uygulamayı çökertmenin gerekçesi olamaz. İki istisna: [setPushToken] (en sonuncusu) ve
 * [handlePushOpen] (ilk 8 geçerli dokunma) tutulur ve initialize sonrası iletilir. Rıza yine uygulanır.
 *
 * `@JvmStatic` + `@JvmOverloads`: Java'dan `Cizeylem.track("ad")` biçiminde çağrılabilir (SPEC §1).
 */
object Cizeylem : AttributionSink {

    @Volatile private var core: Core? = null

    /**
     * initialize ÖNCESİ gelen push çağrıları. Öteki çağrılar o anda düşer (kamu sözleşmesi), ama bu ikisi
     * düşemez: analitiği geç başlatan uygulamada (rıza ekranı, splash) belirteç ve soğuk açılıştaki dokunma
     * initialize'dan önce gelebilir. Belirteçten yalnız en sonuncusu; dokunmalar sırayla, en çok
     * [PENDING_PUSH_OPEN_LIMIT] tane. Rıza çekirdekte uygulanır (rızasız dokunma yazılmaz).
     * [core] ataması ile bekleyenlerin alınması aynı kilit altındadır: arada gelen çağrı kaybolmaz.
     */
    private val pendingLock = Any()
    private var pendingPushToken: String? = null
    private val pendingPushOpens = ArrayList<Pair<Map<String, String>, (() -> Unit)?>>()
    internal const val PENDING_PUSH_OPEN_LIMIT = 8

    /**
     * `Application.onCreate` içinde, ilk Activity başlamadan ÖNCE çağrılmalıdır: geç çağrılırsa ilk
     * `cz_app_opened` kaçar. İkinci çağrı öncekini kapatır (yapılandırma değişikliği senaryosu).
     */
    @JvmStatic
    fun initialize(app: Application, config: Configuration) {
        val mainHandler = Handler(Looper.getMainLooper())
        val scheduler = ThreadScheduler { message -> config.logger?.log("[cizeylem] $message") }
        start(
            Core(
                app = app,
                config = config,
                // Duvar saati: event `time`, `sent_at` ve `session_id` sunucuyla ortak zaman ekseninde.
                now = { System.currentTimeMillis() },
                // Monotonik saat: backoff ve dönme penceresi kullanıcı saatini geri alsa da bozulmaz.
                elapsed = { SystemClock.elapsedRealtime() },
                uuid = { UUID.randomUUID().toString() },
                scheduler = scheduler,
                mainPoster = { task -> mainHandler.post(Runnable { task() }) },
                sender = null,
            ),
        )
    }

    @JvmStatic
    @JvmOverloads
    fun track(name: String, props: Map<String, Any?>? = null) {
        core?.track(name, props)
    }

    /** Anonim kimliği `userId`'ye bağlar; bu çağrıdan SONRAKİ event'ler `user_id` ile gider. */
    @JvmStatic
    @JvmOverloads
    fun identify(userId: String, props: Map<String, Any?>? = null) {
        core?.identify(userId, props)
    }

    /** Bir sonraki event'e iliştirilecek `$set` özelliklerini biriktirir. */
    @JvmStatic
    fun setUserProperties(props: Map<String, Any?>) {
        core?.setUserProperties(props)
    }

    /** Yalnız ilk kez yazılacak `$set_once` özelliklerini biriktirir. */
    @JvmStatic
    fun setUserPropertiesOnce(props: Map<String, Any?>) {
        core?.setUserPropertiesOnce(props)
    }

    /** Sayısal `$add` artışlarını biriktirir; aynı anahtar birden çok kez verilirse toplanır. */
    @JvmStatic
    fun addUserProperties(props: Map<String, Number>) {
        core?.addUserProperties(props)
    }

    /** Silinecek `$unset` anahtarlarını biriktirir. */
    @JvmStatic
    fun unsetUserProperties(keys: List<String>) {
        core?.unsetUserProperties(keys)
    }

    /** Biriken özellikleri bir sonraki event'i beklemeden `$identify` olarak gönderir. */
    @JvmStatic
    @JvmOverloads
    fun sendUserProperties(userId: String? = null) {
        core?.sendUserProperties(userId)
    }

    /**
     * Rızayı kalıcı olarak kaydeder (SPEC §5). `analytics` kapatılırsa kuyruk, `device_id`, oturum ve
     * yaşam döngüsü durumu SİLİNİR; o andan sonraki event'ler toplanmaz.
     */
    @JvmStatic
    fun setConsent(consent: Consent) {
        core?.setConsent(consent)
    }

    /**
     * Geriye uyumluluk: `true` üç rıza anahtarını da kapatır. `false` yalnız `analytics`'i açar;
     * `attribution`/`adSharing` olduğu gibi kalır — reklam kimliği paylaşımı yalnız açık `setConsent`
     * ile açılabilir.
     */
    @JvmStatic
    fun setOptOut(optOut: Boolean) {
        core?.setOptOut(optOut)
    }

    /** `cz_deep_link_opened` üretir; link'ten yalnız `utm_*`, `click_id` ve `campaign_ids` okunur. */
    @JvmStatic
    fun handleDeepLink(url: String) {
        core?.handleDeepLink(url)
    }

    /**
     * Cihazın FCM kayıt belirtecini bildirir. Firebase sınıf yolundaysa SDK belirteci zaten kendisi
     * okur; bu çağrı, belirteci başka bir yerden alan uygulamanın elle vermesi içindir.
     *
     * Olay yalnız gerçekten değiştiğinde gider: ilk kayıt, belirteç değişimi, izin durumu değişimi ve
     * `reset()` sonrası (PLAN-BILDIRIM §7.3).
     *
     * initialize'dan ve rızadan ÖNCE çağrılabilir: belirteç (en sonuncusu) tutulur, SDK başlayıp rıza
     * analitiğe izin verince gönderilir. Rıza gelene dek yalnız bellekte durur; açık bir ret atar.
     */
    @JvmStatic
    fun setPushToken(token: String) {
        val c = synchronized(pendingLock) {
            core ?: run {
                pendingPushToken = token
                null
            }
        } ?: return
        c.setPushToken(token)
    }

    /**
     * Bildirime dokunulduğunda çağrılır; dokunma başına BİR kez (görünme/ulaşma değil). Sunucunun FCM
     * `data`'sına koyduğu `push_run_id` (ondalık dizge) geçerliyse `\$push_opened` olayı `{run_id}` ile
     * gider; yoksa, sayı değilse ya da 1'den küçükse olay GÖNDERİLMEZ. Yükten başka yalnız `deep_link`
     * sözleşmenin parçasıdır. Sunucunun sessiz yoklaması (`silent` = `"1"`) yok sayılır.
     *
     * [initialize][Cizeylem.initialize] ÖNCESİ çağrı (analitiği geç başlatan uygulamada soğuk açılışta
     * olağan) tutulur ve SDK başlayınca iletilir — ilk 8 geçerli dokunma. Rıza yoksa olay yazılmaz.
     * Soğuk açılışta bildirimi açan Activity'nin `onCreate`'inde çağır; initialize'dan önce ya da sonra olması
     * fark etmez.
     */
    @JvmStatic
    fun handlePushOpen(data: Map<String, String>) {
        pushOpen(data, null)
    }

    private fun pushOpen(data: Map<String, String>, onAccepted: (() -> Unit)?) {
        val c = synchronized(pendingLock) {
            core ?: run {
                // Geçersiz yük (run id yok, sessiz yoklama) zaten olay üretmez; sınırlı yeri kaplamasın.
                if (PushOpen.runId(data) != null && pendingPushOpens.size < PENDING_PUSH_OPEN_LIMIT) {
                    pendingPushOpens.add(LinkedHashMap(data) to onAccepted)
                }
                null
            }
        } ?: return
        c.handlePushOpen(data, onAccepted)
    }

    /**
     * Kolaylık: bildirime dokunulunca açılan Activity'nin intent'i. FCM `data` anahtarları intent
     * extras'ı olarak gelir; dizgeye çevrilebilen değerler [handlePushOpen]`(Map)`'e aktarılır.
     * `onCreate`'te `intent`, `onNewIntent`'te yeni intent ile çağır (`onNewIntent`'te önce `setIntent(i)`).
     *
     * Tekilleştirme: olay GERÇEKTEN kuyruğa girdiyse (initialize edilmiş ve rıza açık) intent'e SDK'ya özgü bir
     * işaret extra'sı (`com.cizeylem.bir.push_opened_handled`) ana thread'de konur; aynı süreçte AYNI Intent
     * nesnesiyle sonraki çağrı (ekran dönmesinde `getIntent()` aynı nesneyi verir) olay yazmaz. initialize
     * öncesi ya da rızasız çağrı işaret koymaz: rıza sonradan verilip aynı Intent yeniden verilirse açılma
     * yazılır. Uygulamanın kendi extras'ı (`deep_link` dahil) silinmez.
     *
     * Sınırlar: işaret yalnız bellekteki nesnededir. Activity ya da süreç sistem tarafından yeniden kurulursa
     * ya da Intent kopyalanırsa (trampoline Activity) olay bir kez daha yazılabilir. [handlePushOpen]`(Map)`
     * imzası tekilleştirmez: her çağrı ayrı açılma sayılır.
     */
    @JvmStatic
    fun handlePushOpen(intent: android.content.Intent) {
        val extras = try {
            intent.extras
        } catch (e: RuntimeException) {
            null
        } ?: return
        if (extras.getBoolean(PUSH_HANDLED_EXTRA, false)) return
        val data = LinkedHashMap<String, String>()
        try {
            for (key in extras.keySet()) {
                @Suppress("DEPRECATION")
                val v = extras.get(key)
                if (v is String) data[key] = v else if (v is Number) data[key] = v.toString()
            }
        } catch (e: RuntimeException) {
            return
        }
        pushOpen(data) {
            try {
                intent.putExtra(PUSH_HANDLED_EXTRA, true)
            } catch (e: RuntimeException) {
            }
        }
    }

    private const val PUSH_HANDLED_EXTRA = "com.cizeylem.bir.push_opened_handled"

    @JvmStatic
    fun flush() {
        core?.flush()
    }

    /** Yeni anonim kimlik üretir (çıkış yapıldığında). Sunucuya çağrı yapmaz. */
    @JvmStatic
    fun reset() {
        core?.reset()
    }

    /** O anki `distinct_id`; rıza yokken ya da kimlik henüz kurulmadıysa `null`. */
    @JvmStatic
    fun getDistinctId(): String? = core?.getDistinctId()

    @JvmStatic
    fun stats(): Stats = core?.stats() ?: Stats(0, 0, 0, false)

    // --- AttributionSink (attribution modülünün kapısı) -------------------------------------------
    //
    // BİLİNÇLİ KARAR (0.1.0): `Cizeylem` bu arayüzü uyguladığı için aşağıdaki üç üye genel yüzeyde
    // görünür — Kotlin'de bir arayüz uygulaması `internal` olamaz. Alternatifler (ayrı bir köprü nesnesi,
    // yansımayla bağlama) ya genel yüzeyi başka yerden büyütüyor ya da ProGuard'da kırılıyordu; rıza
    // açısından bir delik yok, çünkü üçü de çekirdeğin rıza kapısından geçer. Bu yüzden olduğu gibi
    // bırakıldı ve BELGELENDİ: README'deki genel API listesinde yer almazlar.

    /**
     * SDK'NIN İÇ KULLANIMI İÇİNDİR, KARARLI API DEĞİLDİR. Yalnız `bir-android-attribution` modülü çağırır;
     * uygulama kodundan çağrılması desteklenmez ve ikinci bir uyarı olmadan değişebilir.
     *
     * Attribution modülü işini buradan başlatır: iş çekirdeğin thread'inde, rıza okunduktan sonra çalışır.
     * `initialize` çağrılmamışsa HİÇ çalışmaz — gidecek yer yokken sinyal toplamak, "okundu" işaretini
     * boşa yakardı.
     */
    override fun withConsent(task: (Consent) -> Unit) {
        core?.withConsent(task)
    }

    /**
     * SDK'NIN İÇ KULLANIMI İÇİNDİR, KARARLI API DEĞİLDİR (bkz. yukarıdaki not).
     * Alanlar `cz_attribution` event'i olarak normal kuyruğa girer (kimlikli, `/v1/batch`).
     */
    override fun sendIdentified(fields: Map<String, Any?>, onDelivered: (Boolean) -> Unit) {
        // Çekirdek yoksa devir OLMADI: çağıran işareti yazmamalı, sinyal sonraki açılışta yeniden okunmalı.
        val c = core ?: return onDelivered(false)
        c.sendAttributionIdentified(fields, onDelivered)
    }

    /**
     * SDK'NIN İÇ KULLANIMI İÇİNDİR, KARARLI API DEĞİLDİR (bkz. yukarıdaki not).
     * Alanlar `/v1/attribution/anon`'a gider; gövdede hiçbir kimlik alanı (`device_id`/`user_id`/
     * `distinct_id`/`gaid`) bulunmaz.
     */
    override fun sendAnonymous(fields: Map<String, Any?>, onDelivered: (Boolean) -> Unit) {
        val c = core ?: return onDelivered(false)
        c.sendAttributionAnonymous(fields, onDelivered)
    }

    // --- testler için ------------------------------------------------------------------------------

    internal fun startForTest(core: Core) = start(core)

    internal fun shutdownForTest() {
        core?.shutdown()
        synchronized(pendingLock) {
            core = null
            pendingPushToken = null
            pendingPushOpens.clear()
        }
    }

    private fun start(next: Core) {
        core?.shutdown()
        val (token, opens) = synchronized(pendingLock) {
            core = next
            val t = pendingPushToken
            val o = ArrayList(pendingPushOpens)
            pendingPushToken = null
            pendingPushOpens.clear()
            t to o
        }
        next.start()
        // Çekirdek işleri tek thread'de sırayla koşar: bunlar açılıştan SONRA işlenir.
        token?.let { next.setPushToken(it) }
        for ((data, onAccepted) in opens) next.handlePushOpen(data, onAccepted)
    }
}
