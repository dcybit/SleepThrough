# 百度地图 SDK 内部大量使用反射与 native 回调，保留其类名与成员避免混淆后崩溃
-keep class com.baidu.** { *; }
-keep interface com.baidu.** { *; }
-keep class vi.com.gdi.bgl.android.java.** { *; }
-dontwarn com.baidu.**

# OkHttp / Okio 可选平台类在编译期缺失时不需要告警
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**