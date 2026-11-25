# ONNX Runtime uses JNI and reflection into ai.onnxruntime.*
-keep class ai.onnxruntime.** { *; }
# zxing-cpp JNI constructs these from native code
-keep class zxingcpp.** { *; }
-dontwarn androidx.camera.core.**
