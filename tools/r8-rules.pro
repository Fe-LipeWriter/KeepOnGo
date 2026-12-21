# KeepOnGo: entradas chamadas pelo Android (manifest) e pelo núcleo Rust via JNI
-keep class dev.keepongo.ui.MainActivity { *; }
-keep class dev.keepongo.service.AgentService { *; }
-keep class dev.keepongo.core.NativeCore { native <methods>; *; }
-keep interface dev.keepongo.core.NativeCore$Listener { *; }
-keep class * implements dev.keepongo.core.NativeCore$Listener { *; }
-keepclassmembers class * { native <methods>; }
-dontobfuscate
-dontwarn **
-allowaccessmodification
