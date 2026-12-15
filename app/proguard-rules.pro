# 保留类名，只做裁剪，不做混淆（降低 JNI / 反射出问题的概率）
-dontobfuscate

# Porcupine 唤醒词（JNI + 反射）
-keep class ai.picovoice.** { *; }
-keep interface ai.picovoice.** { *; }

# Opus 纯 Java 实现
-keep class io.github.jaredmdobson.concentus.** { *; }
-dontwarn io.github.jaredmdobson.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
