# Keep reflection and generated serializers reachable in minified builds.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature
-keep @kotlinx.serialization.Serializable class com.reelkit.app.** { *; }
-keepclassmembers class com.reelkit.app.**$$serializer { *; }
-keep class com.reelkit.app.data.db.** { *; }
-keep class com.reelkit.app.provider.WhatsAppStickerContentProvider { *; }
# Jump3r includes desktop adapters; these Java Sound APIs are never used on Android.
-keep class de.sciss.jump3r.** { *; }
-dontwarn javax.sound.sampled.**

-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
