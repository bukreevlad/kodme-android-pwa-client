# ============================================
# KODME PWA - ProGuard Rules (GeckoView Edition)
# ============================================

# Сохраняем главный класс активности
-keep class com.kodme.pwa.MainActivity { *; }

# Игнорируем предупреждения об отсутствующих классах и устаревшем WebView
-dontwarn android.webkit.**
-dontwarn java.beans.**
-dontwarn org.yaml.snakeyaml.**
-dontnote android.webkit.**

# Игнорируем предупреждения об отсутствующих системных классах Huawei и аналитики
-dontwarn com.huawei.**
-dontwarn android.telephony.HwTelephonyManager

# Сохраняем классы HMS, чтобы R8 их не вырезал и не сломал логику пушей
-keep class com.huawei.hms.** { *; }
-keep class com.huawei.agconnect.** { *; }
-keep class com.huawei.hianalytics.** { *; }

# Игнорируем предупреждения для BouncyCastle (используется внутри HMS для шифрования)
-dontwarn org.bouncycastle.**

# Предотвращаем сжатие JavaScript-интерфейсов 
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Правильное сохранение Kotlin Coroutines
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# === ЗАЩИТА GECKOVIEW ОТ ОБФУСКАЦИИ (Критически важно для предотвращения вылетов) ===
-keep class org.mozilla.** { *; }
-keep interface org.mozilla.** { *; }
-dontwarn org.mozilla.**

# Сохранение атрибутов для корректной работы JNI и нативных модулей
-keepattributes Exceptions, InnerClasses, Signature, SourceFile, LineNumberTable, EnclosingMethod