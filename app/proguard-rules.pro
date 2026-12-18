# ARCore: classes are accessed reflectively from native code.
-keep class com.google.ar.** { *; }
-dontwarn com.google.ar.**

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keep,includedescriptorclasses class com.cameratrack.**$$serializer { *; }
-keepclassmembers class com.cameratrack.** {
    *** Companion;
}
-keepclasseswithmembers class com.cameratrack.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room entities
-keep class com.cameratrack.studio.storage.** { *; }
