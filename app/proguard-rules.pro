# Keep kotlinx.serialization generated serializers for the app's snapshot DTOs.
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.roadcopilot.app.**$$serializer { *; }
-keepclassmembers class com.roadcopilot.app.** { *** Companion; }
