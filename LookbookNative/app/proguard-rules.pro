# Add project specific ProGuard rules here.
# -keepattributes is needed for Compose compiler metrics and crash readability.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Preserve Gson field names in API DTOs and persisted wardrobe records.
-keep class com.lookbook.app.data.** { *; }
-keep class com.lookbook.app.ai.ImageTagger$* { *; }
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault
