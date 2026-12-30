# ReadAloud R8/ProGuard rules (plan Task 6.5)

# kotlinx.serialization: keep generated serializers
-keepattributes *Annotation*
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keep,includedescriptorclasses class org.readaloud.app.data.remote.librivox.dto.** { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.akniga.AknigaBookDataDto { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.akniga.AknigaResBlob { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.yandex.dto.** { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.librofm.dto.** { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.litres.dto.** { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.audible.dto.** { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.remote.applebooks.dto.** { *; }
# Phase 0 ABS bookmark wire body; do not broaden this to future ABS DTO packages.
-keep,includedescriptorclasses class org.readaloud.app.data.remote.abs.AbsBookmark { *; }
# Discovery chart-row payloads (Popular lane retention + shared book view decode)
-keep,includedescriptorclasses class org.readaloud.app.data.repository.DefaultExternalChartsLoader$ChartListingPayload { *; }
-keep,includedescriptorclasses class org.readaloud.app.data.repository.RatingSnapshotPayload { *; }
-keep,includedescriptorclasses class org.readaloud.app.ui.screens.discovery.DiscoveryBookViewModel$ListingPayload { *; }
-dontwarn kotlinx.serialization.**

# Room: keep entities and generated implementations
-keep class org.readaloud.app.data.local.db.entity.** { *; }
-dontwarn androidx.room.paging.**

# Media3: shipped with consumer rules; keep service entry point
-keep class org.readaloud.app.service.PlaybackService { *; }

# Hilt generated code is kept by the plugin's own rules

# OkHttp/Okio ship consumer rules; silence common warnings
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# NewPipeExtractor + Rhino JS engine (rules from upstream TeamNewPipe/NewPipe proguard-rules.pro)
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.mozilla.javascript.* { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.javascript.engine.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.JavaToJSONConverters
-dontwarn org.mozilla.javascript.tools.**
-dontwarn org.mozilla.javascript.**
-keep class javax.script.** { *; }
-dontwarn javax.script.**
-keep class jdk.dynalink.** { *; }
-dontwarn jdk.dynalink.**
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    !static !transient <fields>;
}
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}