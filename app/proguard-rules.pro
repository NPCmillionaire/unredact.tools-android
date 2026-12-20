# zxing-cpp JNI constructs these from native code
-keep class zxingcpp.** { *; }
-dontwarn androidx.camera.core.**
# PdfBox's optional JPEG-2000 decoder; we never decode PDF images (Android's PdfRenderer does)
-dontwarn com.gemalto.jp2.**
