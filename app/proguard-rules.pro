# TV
-keep class androidx.leanback.widget.** { *; }

-keep class com.fongmi.android.tv.bean.** { *; }

# 影视资料缓存按字段名直接由 Gson 序列化，模型字段名不得混淆
-keep class com.fongmi.android.tv.metadata.MediaMetadata { *; }
-keep class com.fongmi.android.tv.metadata.MediaMetadata$Builder { *; }
-keep class com.fongmi.android.tv.metadata.CastMember { *; }
-keep class com.fongmi.android.tv.metadata.MediaComment { *; }
-keep class com.fongmi.android.tv.metadata.EpisodeInfo { *; }
-keep class com.fongmi.android.tv.metadata.MatchConfidence { *; }
-keep class com.fongmi.android.tv.metadata.MetadataCandidate { *; }
-keep class com.fongmi.android.tv.metadata.ScrapeConfig { *; }

-keep class com.fongmi.android.tv.ui.activity.WebActivity {
  public static boolean openWeb(java.lang.String);
  public static java.lang.String getUserAgent();
}

-keep class androidx.core.content.FileProvider {
  public static android.net.Uri getUriForFile(android.content.Context, java.lang.String, java.io.File);
}

# Gson
-keep class com.google.gson.** { *; }

# OkHttp
-dontwarn okhttp3.**
-keep class okio.** { *; }
-keep class okhttp3.** { *; }

# SLF4J
-keep class org.slf4j.** { *; }

# Kotlin
-keep class kotlin.** { *; }

# Nano
-keep class fi.iki.elonen.** { *; }

# Sardine
-keep class com.thegrizzlylabs.sardineandroid.** { *; }

# TVBus
-keep class com.tvbus.engine.** { *; }

# Zxing QRCode ABI
-keep class com.google.zxing.* { *; }
-keep class com.google.zxing.common.BitMatrix { *; }
-keep class com.google.zxing.common.HybridBinarizer { *; }
-keep class com.google.zxing.qrcode.QRCodeReader { *; }
-keep class com.google.zxing.qrcode.QRCodeWriter { *; }
-keep class com.google.zxing.qrcode.decoder.ErrorCorrectionLevel { *; }
