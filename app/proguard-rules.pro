# Keep Vixy entry points and Media3 / Room reflection targets
-keep class com.example.VixyApp { *; }
-keep class com.example.BuildConfig { *; }
-keep class com.example.ui.player.PlayerActivity { *; }
-keep class com.example.playback.VixyPlaybackService { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Keep kotlinx.serialization runtime and InnerTube DTO serializers under R8 minification
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.example.data.source.innertube.**$$serializer { *; }
-keepclassmembers class com.example.data.source.innertube.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.data.source.innertube.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio clean R8 rules
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# NewPipeExtractor + Mozilla Rhino JS engine rules
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter { *; }
-dontwarn org.mozilla.javascript.tools.**
-dontwarn org.mozilla.javascript.JavaToJSONConverters
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

