# Keep reflection and generated serializers reachable in minified builds.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature
-keep @kotlinx.serialization.Serializable class ** { *; }
-keepclassmembers class **$$serializer { *; }
-keep class androidx.room.** { *; }
-keep class androidx.sqlite.** { *; }
-keep class androidx.media3.** { *; }
-keep class de.sciss.jump3r.** { *; }
-keep class com.google.android.gms.ads.** { *; }
-keep class com.reelkit.app.WhatsAppStickerContentProvider { *; }
