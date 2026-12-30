# Names stay as they are, so that the fault reports of viewers can be read
-dontobfuscate
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable

# Saved to files and read back
-keep class com.chosenplayer.tv.model.** { *; }
-keep @kotlinx.serialization.Serializable class com.chosenplayer.tv.** { *; }

# Called from the Telegram library, which is not Java
-keep class org.drinkless.tdlib.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
