# Keep kotlinx.serialization descriptors & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class com.cyril.workouttracker.**
-keep class <1> { *; }
-if @kotlinx.serialization.Serializable class com.cyril.workouttracker.**
-keep,includedescriptorclasses class <1>$$serializer { *; }
-if @kotlinx.serialization.Serializable class com.cyril.workouttracker.**
-keepclassmembers class <1> {
    *** Companion;
}
-if @kotlinx.serialization.Serializable class com.cyril.workouttracker.**
-keepclasseswithmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
