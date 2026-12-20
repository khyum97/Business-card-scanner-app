# OpenCV binds the Java wrappers to native functions through JNI.
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
# ONNX Runtime Java/JNI bindings invoked from native code.
-keep class ai.onnxruntime.** { *; }
