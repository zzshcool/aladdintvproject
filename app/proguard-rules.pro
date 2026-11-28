# Aladdin VOD ProGuard / R8 Rules
-keep class com.aladdin.tv.vod.model.** { *; }
-keep class com.aladdin.tv.vod.data.VodSiteHealthRecord { *; }
-keep class com.aladdin.tv.vod.data.VodSiteHealthStatus { *; }
-keep class com.aladdin.tv.vod.update.VodAppVersionInfo { *; }

# Keep OkHttp / Okio internal platform classes safely
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
