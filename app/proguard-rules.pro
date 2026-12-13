# ProGuard / R8 rules — Local FM (chuẩn android-build API 37.2 / AGP 9.5.3)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# DeepBridge UID 2000 daemon entry point (invoked via app_process64 outside Manifest)
-keep class dev.bosz.localfm.DeepBridgeDaemon { *; }
-keep class dev.bosz.localfm.DeepBridgeDaemon$* { *; }

# ONNX Runtime JNI
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# PDFBox Android & Apache Commons Compress / XZ
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
