# Aladdin VOD ProGuard / R8 Rules
-keep class com.aladdin.tv.vod.model.** { *; }
-keep class com.aladdin.tv.vod.data.VodSiteHealthRecord { *; }
-keep class com.aladdin.tv.vod.data.VodSiteHealthStatus { *; }
-keep class com.aladdin.tv.vod.update.VodAppVersionInfo { *; }
-keep class com.aladdin.tv.vod.parser.VodExtractedStream { *; }

# Keep Media3 ExoPlayer dynamically instantiated components
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.datasource.** { *; }
-keep class androidx.media3.ui.** { *; }
-dontwarn androidx.media3.**

# Keep OkHttp / Okio internal platform classes safely
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
