# MaiTouch DX Android ProGuard rules
-keep class com.maitouch.dx.engine.** { *; }
-keep class com.maitouch.dx.game.** { *; }
# JNI entry points
-keepclasseswithmembernames class * {
    native <methods>;
}
