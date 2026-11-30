# Çekirdek modül `isMinifyEnabled = false` ile yayınlanır; bu kurallar AAR'ın içinde tüketicinin R8'ine geçer.
# Amaç dar: genel API'yi (Java çağıranlar ve yansımayla erişen araçlar için) korumak.

# Genel yüzey: Cizeylem, Configuration, Consent, Stats, Logger.
# `com.cizeylem.bir.*` yalnız bu paketi kapsar; `com.cizeylem.bir.internal.**` bilinçli olarak dışarıdadır:
# iç sınıfların adı korunmaz, küçülmesi ve karartılması istenir.
-keep public class com.cizeylem.bir.* {
    public protected *;
}

# Kotlin'in genel API'de ürettiği yardımcılar (örn. @JvmOverloads köprüleri) yukarıdaki kuralla korunur.
# org.json platformun parçasıdır ve SDK onu YANSIMA ile kullanmaz; ek kural gerekmez.
# Yansıma yalnız Firebase'in VARLIĞINI sınamak için kullanılır (Class.forName, aşağıya bakın); SDK
# kendi sınıflarından hiçbirine yansımayla erişmez, bu yüzden -keepclassmembers kuralı da yoktur.

# firebase-messaging `compileOnly` bağımlılıktır: Firebase kullanmayan uygulamada bu sınıflar yoktur ve
# R8 "Missing class" uyarısı verir (AGP 8'de hata). Kod zaten sınıf yokluğuna hazırdır — push sessizce
# kapanır — bu yüzden uyarı susturulur. KURAL EKLEMEZ: Firebase varsa tüketicinin kendi kuralları geçerlidir.
-dontwarn com.google.firebase.messaging.**
-dontwarn com.google.android.gms.tasks.**
