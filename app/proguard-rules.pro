# Keep native methods, enclosing classes, and JNI bridge classes
-keepclasseswithmembers,includedescriptorclasses class * {
    native <methods>;
}

# RHVoice JNI calls these methods by name from native code. Keep the callback
# contract and every implementation through shrinking as well as obfuscation.
-keep class helium314.keyboard.tts.RhVoiceNativeBridge { *; }
-keep interface helium314.keyboard.tts.RhVoiceNativeBridge$SynthesisStreamCallback { *; }
-keep class * implements helium314.keyboard.tts.RhVoiceNativeBridge$SynthesisStreamCallback { *; }
-keep class com.android.inputmethod.latin.utils.WordInputEventForPersonalization { *; }
-keep class org.futo.voiceinput.whisper.** { *; }
-keep class helium314.keyboard.latin.voice.WhisperEngine { *; }
-keep class helium314.keyboard.latin.utils.JniUtils { *; }

# Keep classes that are used as a parameter type of methods that are also marked as keep
# to preserve changing those methods' signature.
-keep class helium314.keyboard.latin.dictionary.Dictionary
-keep class helium314.keyboard.latin.NgramContext
-keep class helium314.keyboard.latin.makedict.ProbabilityInfo

# Keep custom Views inflated via LayoutInflater / XML
-keep class helium314.keyboard.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Keep kotlinx.serialization serializers & annotations used dynamically
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class helium314.keyboard.**$$serializer { *; }
-keepclassmembers class helium314.keyboard.** {
    *** Companion;
}
-keepclassmembers class helium314.keyboard.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class helium314.keyboard.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyTypeSerializer { *; }

# Keep enum values()/valueOf() for persisted preference/layout/theme string parsing
-keepclassmembers enum helium314.keyboard.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Kotpass (.kdbx) XML & crypto models
-keep class app.keemobile.kotpass.** { *; }
-dontwarn org.slf4j.**

# Keep readable stack traces for on-device LogKeeper reports
-keepattributes SourceFile,LineNumberTable
-dontobfuscate
