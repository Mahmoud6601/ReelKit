# Keep reflection and generated serializers reachable in minified builds.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature
-keep @kotlinx.serialization.Serializable class ** { *; }
-keepclassmembers class **$$serializer { *; }
-keep class androidx.room.** { *; }
-keep class androidx.sqlite.** { *; }
-keep class androidx.media3.** { *; }
# Jump3r includes desktop adapters; these Java Sound APIs are never used on Android.
-keep class de.sciss.jump3r.** { *; }
-dontwarn javax.sound.sampled.**
-keep class kotlinx.serialization.** { *; }
-keep class com.reelkit.app.data.db.** { *; }
-keep class com.google.android.gms.ads.** { *; }
-keep class com.google.android.ump.** { *; }
-keep class com.reelkit.app.provider.WhatsAppStickerContentProvider { *; }
