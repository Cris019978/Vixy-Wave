# Keep Vixy entry points and Media3 / Room reflection targets
-keep class com.example.VixyApp { *; }
-keep class com.example.ui.player.PlayerActivity { *; }
-keep class com.example.playback.VixyPlaybackService { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Keep NewPipeExtractor and Rhino JS engine required for stream signature deciphering
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.mozilla.javascript.tools.**
-dontwarn javax.annotation.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

