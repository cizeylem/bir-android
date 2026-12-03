package com.cizeylem.bir.internal

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import com.cizeylem.bir.Cizeylem
import com.cizeylem.bir.Configuration
import com.cizeylem.bir.Consent
import com.cizeylem.bir.Logger
import com.cizeylem.bir.TestScheduler
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * `$push_token` sözleşmesi (PLAN-BILDIRIM §5.2, §7.3). Testlerin tamamı Firebase'siz bir sınıf
 * yolunda koşar: üretim yolundaki `FirebaseToken` bu yüzden burada hep "yok" der ve bu, kendi
 * başına bir testtir.
 */
// targetSdk 36 Java 21 ister; ortamda JDK 17 var, bu yüzden sandbox SDK 34'e sabitlenir.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PushTokenTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var sch: TestScheduler
    private val sent = ArrayList<String>()
    private val logs = ArrayList<String>()
    private var clock = 1_700_000_000_000L
    private var ids = 0

    private fun dir() = File(app.noBackupFilesDir, "cizeylem")

    @Before fun setUp() {
        dir().deleteRecursively()
        sch = TestScheduler()
    }

    @After fun tearDown() {
        Cizeylem.shutdownForTest()
        dir().deleteRecursively()
    }

    private fun init() {
        sch = TestScheduler()
        Cizeylem.startForTest(
            Core(
                app = app,
                config = Configuration("ck_w_test", logger = Logger { logs.add(it) }),
                now = { clock },
                elapsed = { 10_000L },
                uuid = { "uuid-${++ids}" },
                scheduler = sch,
                mainPoster = { it() },
                sender = { body -> sent.add(body); Response(Outcome.OK, null) },
            ),
        )
    }

    private fun grant() {
        Cizeylem.setConsent(Consent(analytics = true))
        sch.run()
        Cizeylem.flush()
        sch.run()
        sent.clear()
    }

    /** Kuyruğu boşaltır; gönderilen gövdelerin tamamını döner. */
    private fun drain(): String {
        sch.run()
        Cizeylem.flush()
        sch.run()
        return sent.joinToString("\n")
    }

    private fun pushEvents(body: String) =
        Regex(Regex.escape("\"event\":\"\$push_token\"")).findAll(body).count()

    private fun notificationsEnabled(enabled: Boolean) {
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(enabled)
    }

    // --- Firebase yokluğu -------------------------------------------------------------------------

    @Test fun `firebase yoksa push sessizce kapanir`() {
        assertFalse("test sınıf yolunda Firebase olmamalı", FirebaseToken.isPresent())
        init()
        grant()
        // Çekirdek açılışı Firebase'den token okumayı dener: ne olay üretilir ne istisna atılır.
        val body = drain()
        assertEquals(0, pushEvents(body))
        // İstek hiç yola çıkmaz: çağrı `false` döner, istisna atmaz.
        assertFalse(FirebaseToken.request { })
    }

    // --- değişim kuralı ---------------------------------------------------------------------------

    @Test fun `token yalniz degistiginde olay uretir`() {
        init()
        grant()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(1, pushEvents(drain()))
        sent.clear()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(0, pushEvents(drain()))
        sent.clear()
        Cizeylem.setPushToken("fcm-token-2")
        assertEquals(1, pushEvents(drain()))
    }

    @Test fun `olay sozlesmedeki props'u tasir`() {
        notificationsEnabled(true)
        init()
        grant()
        Cizeylem.setPushToken("fcm-token-1")
        val body = drain()
        assertTrue(body.contains("\"token\":\"fcm-token-1\""))
        // FCM'de sandbox yoktur; sunucu ucu production/sandbox dışını reddeder.
        assertTrue(body.contains("\"environment\":\"production\""))
        assertTrue(body.contains("\"permission\":\"authorized\""))
    }

    @Test fun `yeni surecte ayni token yeniden gonderilmez`() {
        init()
        grant()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(1, pushEvents(drain()))
        sent.clear()
        // Yeni süreç: aynı disk, yeni çekirdek. "Oturumda bir kez" bile olmamalı (spec §7.3).
        Cizeylem.shutdownForTest()
        init()
        Cizeylem.setConsent(Consent(analytics = true))
        sch.run()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(0, pushEvents(drain()))
    }

    // --- izin -------------------------------------------------------------------------------------

    @Test fun `izin durumu sorulmadan okunur`() {
        notificationsEnabled(false)
        assertEquals(PushPermission.DENIED, PushPermission.read(app))
        notificationsEnabled(true)
        assertEquals(PushPermission.AUTHORIZED, PushPermission.read(app))
        // İzin İSTEME yüzeyi yok: okuyucu yalnız okur (spec §5.2 — izin uygulamanın akışının işi).
        val names = PushPermission::class.java.methods.map { it.name.lowercase() }
        assertFalse(names.any { it.contains("request") || it.contains("ask") })
    }

    @Test fun `izin degisimi yeni olay uretir`() {
        notificationsEnabled(true)
        init()
        grant()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(1, pushEvents(drain()))
        sent.clear()
        notificationsEnabled(false)
        Cizeylem.setPushToken("fcm-token-1")
        val body = drain()
        assertEquals(1, pushEvents(body))
        assertTrue(body.contains("\"permission\":\"denied\""))
    }

    // --- bozuk token (denetim odağı 3) ------------------------------------------------------------

    @Test fun `bozuk token reddedilir`() {
        init()
        grant()
        Cizeylem.setPushToken("")
        Cizeylem.setPushToken("   ")
        Cizeylem.setPushToken("a".repeat(4097))
        Cizeylem.setPushToken("bos luk")
        Cizeylem.setPushToken("satir\nsonu")
        assertEquals(0, pushEvents(drain()))
        sent.clear()
        // Sınırdaki değer geçerlidir: 4096 kabul edilir.
        Cizeylem.setPushToken("a".repeat(4096))
        assertEquals(1, pushEvents(drain()))
    }

    // --- reset (spec §5.1 kural 3) ----------------------------------------------------------------

    @Test fun `reset sonrasi token yeniden gonderilir`() {
        init()
        grant()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(1, pushEvents(drain()))
        sent.clear()
        Cizeylem.reset()
        sch.run()
        Cizeylem.setPushToken("fcm-token-1")
        val body = drain()
        // reset() yeni distinct_id üretir; token yeni kişiye bağlanmazsa cihaz hedeflenemez olur.
        assertEquals(1, pushEvents(body))
        assertTrue(body.contains("\"distinct_id\":\"${Cizeylem.getDistinctId()}\""))
    }

    // --- rıza -------------------------------------------------------------------------------------

    @Test fun `riza yokken token diske yazilmaz`() {
        init()
        Cizeylem.setPushToken("fcm-token-1")
        sch.run()
        assertEquals(0, pushEvents(drain()))
        assertFalse(File(dir(), "push").exists())
    }

    // --- handlePushOpen sözleşmesi ----------------------------------------------------------------

    @Test fun `gecerli run id olay uretir ve props yalniz run_id`() {
        init()
        grant()
        Cizeylem.handlePushOpen(mapOf("push_run_id" to "42", "deep_link" to "myapp://o", "x" to "y"))
        val body = drain()
        assertEquals(1, Regex(Regex.escape("\"event\":\"\$push_opened\"")).findAll(body).count())
        assertTrue(body, body.contains("\"props\":{\"run_id\":42}"))
    }

    @Test fun `gecersiz run id olay uretmez`() {
        init()
        grant()
        for (v in listOf("abc", "0", "-1", "+5", "", "1.5", "99999999999999999999")) {
            Cizeylem.handlePushOpen(mapOf("push_run_id" to v))
        }
        Cizeylem.handlePushOpen(mapOf("deep_link" to "myapp://o"))
        Cizeylem.handlePushOpen(mapOf("silent" to "1", "push_run_id" to "7"))
        assertEquals("", drain())
    }

    @Test fun `intent extras run id tasir`() {
        init()
        grant()
        val intent = android.content.Intent().putExtra("push_run_id", "42").putExtra("deep_link", "myapp://o")
        Cizeylem.handlePushOpen(intent)
        val body = drain()
        assertTrue(body, body.contains("\"props\":{\"run_id\":42}"))
        assertEquals(1, Regex(Regex.escape("\$push_opened")).findAll(body).count())
    }

    @Test fun `ayni intent iki kez verilince tek olay ve uygulama extralari durur`() {
        init()
        grant()
        val intent = android.content.Intent().putExtra("push_run_id", "42").putExtra("deep_link", "myapp://o")
        Cizeylem.handlePushOpen(intent)
        sch.run() // işaret çekirdek thread'inden ana thread'e döner
        Cizeylem.handlePushOpen(intent)
        assertEquals("myapp://o", intent.getStringExtra("deep_link"))
        assertEquals("42", intent.getStringExtra("push_run_id"))
        assertEquals(1, Regex(Regex.escape("\$push_opened")).findAll(drain()).count())
    }

    private val handled = "com.cizeylem.bir.push_opened_handled"
    private fun opens(body: String) = Regex(Regex.escape("\$push_opened")).findAll(body).count()

    @Test fun `rizasiz cagri isaret koymaz sonra riza verilince ayni intent tek olay yazar`() {
        init()
        val intent = android.content.Intent().putExtra("push_run_id", "42")
        Cizeylem.handlePushOpen(intent)
        sch.run()
        assertFalse(intent.getBooleanExtra(handled, false))
        grant()
        Cizeylem.handlePushOpen(intent)
        sch.run()
        assertTrue(intent.getBooleanExtra(handled, false))
        Cizeylem.handlePushOpen(intent)
        assertEquals(1, opens(drain()))
    }

    @Test fun `initialize oncesi cagri isaret koymaz`() {
        val intent = android.content.Intent().putExtra("push_run_id", "42")
        Cizeylem.handlePushOpen(intent)
        assertFalse(intent.getBooleanExtra(handled, false))
    }

    @Test fun `gecersiz yukte isaret konmaz`() {
        init()
        grant()
        val intent = android.content.Intent().putExtra("push_run_id", "abc")
        Cizeylem.handlePushOpen(intent)
        sch.run()
        assertFalse(intent.hasExtra(handled))
        assertEquals(0, opens(drain()))
    }

    @Test fun `iki farkli intent iki olay yazar`() {
        init()
        grant()
        Cizeylem.handlePushOpen(android.content.Intent().putExtra("push_run_id", "42"))
        Cizeylem.handlePushOpen(android.content.Intent().putExtra("push_run_id", "42"))
        assertEquals(2, opens(drain()))
    }

    @Test fun `Number extra run id olarak kabul edilir`() {
        init()
        grant()
        Cizeylem.handlePushOpen(android.content.Intent().putExtra("push_run_id", 42L))
        val body = drain()
        assertTrue(body, body.contains("\"props\":{\"run_id\":42}"))
    }

    @Test fun `initialize oncesi ve rizasiz cagri olay uretmez`() {
        Cizeylem.handlePushOpen(mapOf("push_run_id" to "42"))
        init()
        Cizeylem.handlePushOpen(mapOf("push_run_id" to "42"))
        assertEquals("", drain())
    }

    // --- initialize ve rıza öncesi ----------------------------------------------------------------
    //
    // Analitiği geç başlatan uygulamada (rıza ekranı, splash) belirteç ve soğuk açılıştaki dokunma
    // initialize'dan ÖNCE gelebilir. Eskiden düşüyorlardı; artık tutulup SDK başlayınca iletilir.
    // Rıza yine uygulanır: belirteç rıza gelene dek yalnız bellekte bekler, rızasız dokunma yazılmaz.

    /** Önceki bir süreçte rıza verilmiş kullanıcı: rıza diske yazılır, sonraki çekirdek onu okur. */
    private fun persistConsent() {
        init()
        grant()
        Cizeylem.shutdownForTest()
    }

    @Test fun `initialize oncesi token baslayip riza gelince gider yalniz sonuncusu`() {
        Cizeylem.setPushToken("fcm-old")
        Cizeylem.setPushToken("fcm-new")
        init()
        assertEquals("rıza yokken gitmez", 0, pushEvents(drain()))
        assertFalse("rıza yokken diske iz yok", File(dir(), "push").exists())
        Cizeylem.setConsent(Consent(analytics = true))
        val body = drain()
        assertEquals(1, pushEvents(body))
        assertTrue(body, body.contains("\"token\":\"fcm-new\""))
    }

    @Test fun `riza oncesi elle verilen token riza gelince gider`() {
        init()
        Cizeylem.setPushToken("fcm-token-1")
        assertEquals(0, pushEvents(drain()))
        Cizeylem.setConsent(Consent(analytics = true))
        assertEquals(1, pushEvents(drain()))
    }

    @Test fun `riza reddi bekleyen tokeni atar`() {
        init()
        Cizeylem.setPushToken("fcm-token-1")
        sch.run()
        Cizeylem.setConsent(Consent(analytics = false))
        sch.run()
        Cizeylem.setConsent(Consent(analytics = true))
        assertEquals("açık bir retten önce gelen token sonradan gönderilmez", 0, pushEvents(drain()))
    }

    @Test fun `initialize oncesi dokunma rizasi olan kullanicida gider ve intent isaretlenir`() {
        persistConsent()
        // Soğuk açılış: Activity onCreate'te, uygulama analitiği henüz başlatmamışken.
        val intent = android.content.Intent().putExtra("push_run_id", "42")
        Cizeylem.handlePushOpen(intent)
        assertFalse("kuyruğa girmeden işaret yok", intent.getBooleanExtra(handled, false))
        init()
        val body = drain()
        assertEquals(1, opens(body))
        assertTrue(body, body.contains("\"props\":{\"run_id\":42}"))
        assertTrue("olay kuyruğa girince işaret konur", intent.getBooleanExtra(handled, false))
    }

    @Test fun `initialize oncesi dokunma riza yoksa yazilmaz`() {
        Cizeylem.handlePushOpen(mapOf("push_run_id" to "42"))
        init()
        Cizeylem.setConsent(Consent(analytics = true))
        assertEquals("rızasız yapılmış dokunma rıza sonradan gelse de yazılmaz", 0, opens(drain()))
    }

    @Test fun `initialize oncesi dokunmalar sinirli ve gecersizler yer kaplamaz`() {
        persistConsent()
        Cizeylem.handlePushOpen(mapOf("push_run_id" to "abc")) // geçersiz: tutulmaz
        Cizeylem.handlePushOpen(mapOf("silent" to "1", "push_run_id" to "5")) // sessiz yoklama
        for (run in 1..(Cizeylem.PENDING_PUSH_OPEN_LIMIT + 3)) {
            Cizeylem.handlePushOpen(mapOf("push_run_id" to run.toString()))
        }
        init()
        val body = drain()
        val runs = Regex("\"run_id\":(\\d+)").findAll(body).map { it.groupValues[1].toInt() }.toList()
        assertEquals((1..Cizeylem.PENDING_PUSH_OPEN_LIMIT).toList(), runs)
    }

    @Test fun `bekleyenler testler arasinda sizmaz`() {
        Cizeylem.setPushToken("fcm-leak")
        Cizeylem.handlePushOpen(mapOf("push_run_id" to "9"))
        Cizeylem.shutdownForTest()
        init()
        grant()
        val body = drain()
        assertEquals(0, pushEvents(body))
        assertEquals(0, opens(body))
    }

    @Test fun `sessiz yoklama yok sayilir`() {
        // silent="1" yükü kullanıcıya hiçbir şey göstermemeli, uygulamada iş tetiklememeli.
        assertNull(PushOpen.deepLink(mapOf("silent" to "1")))
        assertNull(PushOpen.deepLink(mapOf("silent" to "1", "deep_link" to "myapp://o")))
        // deep_link dışındaki anahtarlar sözleşmenin parçası değildir.
        assertEquals("myapp://o", PushOpen.deepLink(mapOf("deep_link" to "myapp://o", "baska" to "x")))
        assertNull(PushOpen.deepLink(mapOf("baska" to "x")))
        assertNull(PushOpen.deepLink(emptyMap()))
        assertEquals(42L, PushOpen.runId(mapOf("push_run_id" to "42")))
        assertNull(PushOpen.runId(mapOf("push_run_id" to "0")))
    }
}
