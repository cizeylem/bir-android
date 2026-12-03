package com.cizeylem.bir.internal

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.google.firebase.messaging.FirebaseMessaging
import java.io.File
import java.io.IOException

/**
 * Push belirteci sözleşmesi (PLAN-BILDIRIM §5.2, §7.3).
 *
 * Belirteç `context`'e KONMAZ: `context` alanları ClickHouse kolonlarına yazılıyor, belirteç ise
 * kişisel veridir ve yalnız PostgreSQL'de durur. Bunun yerine `$push_token` sistem olayıyla,
 * `$identify`'ın kardeşi olarak gider ve sunucu onu ingest'in sıcak yolundan ayırır.
 *
 * Olay YALNIZ dört durumda üretilir: ilk kayıt, belirteç değişimi, izin durumu değişimi ve
 * `reset()` sonrası. Her açılışta değil, oturumda bir kez bile değil — bu yüzden en son gönderilen
 * (belirteç, izin) çifti diske yazılır.
 */
internal const val EVENT_PUSH_TOKEN = "\$push_token"

/** Bildirime dokunma olayı (PROTOCOL `$push_opened`); SDK bu olayı yalnız `handlePushOpen`'dan üretir; kamu `track` `$` önekli olay adlarını süzmez, sunucu beyaz listeye ve tur doğrulamasına güvenir. */
internal const val EVENT_PUSH_OPENED = "\$push_opened"

/**
 * Android'de ortam HER ZAMAN `production`'dır: FCM'de APNs'in sandbox/production ayrımı yoktur.
 * Sunucu ucu `production`/`sandbox` dışını reddeder, o yüzden değer burada sabittir.
 */
internal const val PUSH_ENVIRONMENT = "production"

/** Sunucunun kabul ettiği üst sınır (`ingest.ValidatePushToken`); aşan değer sessizce düşmez, sayılarak reddedilir. */
internal const val MAX_PUSH_TOKEN_LENGTH = 4096

/**
 * Bildirim izni SORULMADAN okunur. İzin istemek uygulamanın kendi akışının işidir (spec §5.2):
 * izin yanlış anda sorulursa o kullanıcı kalıcı olarak kaybedilir ve SDK bu kararı uygulamadan alamaz.
 * Bu yüzden burada yalnız `read` vardır; istek yüzeyi bilerek yoktur.
 *
 * `NotificationManagerCompat.areNotificationsEnabled()` ile aynı okuma; androidx bağımlılığı
 * eklememek için (SPEC §1 "sıfır üçüncü taraf bağımlılık") platform API'si doğrudan çağrılır.
 */
internal object PushPermission {
    const val AUTHORIZED = "authorized"
    const val DENIED = "denied"
    const val UNKNOWN = "unknown"

    fun read(context: Context): String = try {
        if (Build.VERSION.SDK_INT >= 24) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            when {
                nm == null -> UNKNOWN
                nm.areNotificationsEnabled() -> AUTHORIZED
                else -> DENIED
            }
        } else {
            // API 21-23: `areNotificationsEnabled` yok. Kullanıcının kapatması yalnız gizli AppOps
            // çağrısıyla okunabilir; onu yansımayla zorlamak yerine varsayılan "açık" raporlanır.
            AUTHORIZED
        }
    } catch (e: RuntimeException) {
        UNKNOWN
    }
}

/**
 * FCM kayıt belirtecini `firebase-messaging` ÇALIŞMA ZAMANI BAĞIMLILIĞI OLMADAN okur
 * (`compileOnly`; `AdvertisingId`'deki bağımlılıksız erişim deseninin kardeşi).
 *
 * Firebase sınıf yolunda yoksa push özelliği SESSİZCE kapanır: ne olay üretilir ne istisna atılır —
 * analitik, Firebase kullanmayan bir uygulamayı çökertmenin gerekçesi olamaz.
 */
internal object FirebaseToken {
    private const val CLASS = "com.google.firebase.messaging.FirebaseMessaging"

    fun isPresent(): Boolean = try {
        Class.forName(CLASS, false, FirebaseToken::class.java.classLoader)
        true
    } catch (e: ClassNotFoundException) {
        false
    } catch (e: LinkageError) {
        false
    }

    /**
     * Belirteci ister; başarıda [onToken] (Firebase'in kendi thread'inde, çoğunlukla ana thread)
     * çağrılır. İstek hiç yola çıkmadıysa `false` döner.
     *
     * `getInstance()` Firebase hiç kurulmamışsa (google-services.json yok) `IllegalStateException`
     * atar: bu da "push yok" demektir, hata değil.
     */
    fun request(onToken: (String) -> Unit): Boolean {
        if (!isPresent()) return false
        return try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrEmpty()) onToken(token)
            }
            true
        } catch (e: NoClassDefFoundError) {
            // Sınıf var ama bağımlılıkları eksik (kısmen küçültülmüş uygulama).
            false
        } catch (e: RuntimeException) {
            false
        }
    }
}

/**
 * Bildirime dokunulduğunda gelen `data` yükünün sözleşmesi. YALNIZ `push_run_id` (ölçüm), `deep_link`
 * (açılacak sayfa) ve `silent` okunur; başka hiçbir anahtar sözleşmenin parçası değildir.
 *
 * `silent: "1"` sunucunun uninstall yoklamasıdır (faz D): kullanıcıya hiçbir şey gösterilmemeli ve
 * uygulamada hiçbir iş tetiklenmemeli — bu yüzden deep link taşısa bile yok sayılır.
 */
internal object PushOpen {
    const val KEY_DEEP_LINK = "deep_link"
    const val KEY_SILENT = "silent"
    const val KEY_RUN_ID = "push_run_id"

    /**
     * Açılabilir OLMAYAN şemalar. Link sunucudan (kampanya alanından) gelir; uygulamanın içini
     * okuyan ya da betik çalıştıran bir şemayı bildirimden açmak, bildirimi yetki yükseltme aracına
     * çevirirdi. `intent:` ayrıca `ACTION_VIEW` ile çözülürse başka bileşene atlamaya izin verir.
     */
    private val BLOCKED = setOf("javascript", "file", "content", "intent", "data", "about", "jar")

    fun deepLink(data: Map<String, String>): String? {
        if (data[KEY_SILENT] == "1") return null
        return data[KEY_DEEP_LINK]?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Sunucunun `push_run_id`'si FCM `data`'da ONDALIK DİZGE olarak gelir. Yalnız rakamlardan oluşan,
     * 1 ya da daha büyük ve Long'a sığan değer geçerlidir; yok / sayı değil / 0 / negatif / "+5" / taşan
     * değer için `null` döner ve olay GÖNDERİLMEZ (sunucu aynı kuralla `push_opened_invalid` der).
     */
    fun runId(data: Map<String, String>): Long? {
        if (data[KEY_SILENT] == "1") return null
        val raw = data[KEY_RUN_ID]?.trim() ?: return null
        if (raw.isEmpty() || raw.any { it !in '0'..'9' }) return null
        return raw.toLongOrNull()?.takeIf { it >= 1 }
    }

    /** Şemasız ("ac"), boş ya da engelli şemalı link yönlendirilmez. */
    fun routable(link: String): Boolean {
        val i = link.indexOf(':')
        if (i <= 0 || i == link.length - 1) return false
        val scheme = link.substring(0, i).lowercase()
        if (scheme in BLOCKED) return false
        // Şema sözdizimi (RFC 3986): harfle başlar, harf/rakam/+/-/. ile sürer.
        if (!scheme[0].isLetter()) return false
        return scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
    }
}

/**
 * Değişim kuralının sahibi: en son GÖNDERİLEN (belirteç, izin) çiftini diskte tutar ve yalnız
 * gerçekten değiştiğinde olay ürettirir.
 *
 * Durum diske yazılır, belleğe değil: süreç her açılışta Firebase'den aynı belirteci okur ve bellekte
 * tutulsaydı her açılış bir olay üretirdi (spec §7.3 "oturumda bir kez bile değil").
 *
 * Yalnız çekirdeğin thread'inden çağrılır; kendi kilidi yoktur.
 */
internal class PushTokenTracker(
    private val file: File,
    private val permission: () -> String,
    private val emit: (Map<String, Any?>) -> Unit,
) {
    fun submit(raw: String) {
        val token = normalize(raw) ?: return
        val perm = permission()
        val state = "$token\n$perm"
        if (readState() == state) return
        emit(
            linkedMapOf(
                "token" to token,
                "environment" to PUSH_ENVIRONMENT,
                "permission" to perm,
            ),
        )
        // Olaydan SONRA yazılır: yazma düşerse en kötü ihtimalle olay bir kez daha gider ve sunucu
        // upsert'i onu zaten tekrar-güvenli karşılar. Ters sırada ise olay büsbütün kaybolurdu.
        writeState(state)
    }

    /**
     * `reset()` sonrası aynı belirteç YENİDEN gönderilsin diye durumu düşürür. Gerekçe: `reset()`
     * yeni bir `distinct_id` üretir; cihaz yeni kişiye bağlanmazsa hiç hedeflenemez hale gelir
     * (spec §5.1 kural 3: "reset token'ı düşürmez, sahipliğini düşürür").
     */
    fun forget() {
        try {
            file.delete()
        } catch (e: SecurityException) {
            // Silinemediyse yeni kimlik bir sonraki belirteç/izin değişimine kadar bağlanmaz; çökmez.
        }
    }

    private fun readState(): String? = try {
        if (!file.isFile) null else file.readText(Charsets.UTF_8)
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun writeState(state: String) {
        try {
            atomicWrite(file, state.toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
        }
    }

    /**
     * Sunucunun `ValidatePushToken` kuralının aynısı: boş olamaz, 4096 karakteri aşamaz, boşluk ya da
     * denetim karakteri içeremez. Bozuk belirteç kaydedilseydi her gönderim hata verir ve kalıcı hata
     * sanılırdı; sunucu da onu `push_token_invalid` ile sayarak düşürüyor.
     */
    private fun normalize(raw: String): String? {
        val token = raw.trim()
        if (token.isEmpty() || token.length > MAX_PUSH_TOKEN_LENGTH) return null
        if (token.any { it <= ' ' || it == '\u007f' }) return null
        return token
    }
}
