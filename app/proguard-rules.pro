# 百度地图 SDK 内部大量使用反射与 native 回调，保留其类名与成员避免混淆后崩溃
-keep class com.baidu.** { *; }
-keep interface com.baidu.** { *; }
-keep class vi.com.gdi.bgl.android.java.** { *; }
-dontwarn com.baidu.**

# OkHttp / Okio 可选平台类在编译期缺失时不需要告警
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# release 剥离日志调用，避免签到码/响应体/objectId 等敏感信息残留到生产包
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
    public static *** wtf(...);
}