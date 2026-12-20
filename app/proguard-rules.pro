# Keep kotlinx.serialization descriptors & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.cyril.workouttracker.data.**$$serializer { *; }
-keepclassmembers class com.cyril.workouttracker.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.cyril.workouttracker.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.cyril.workouttracker.data.** { *; }
