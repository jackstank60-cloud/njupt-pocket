# 保留所有 WebView JavascriptInterface 注解方法与桥接类，防止 Release/R8 混淆导致桥接失效
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class **.NjuptBridge { *; }
-keep class **.PortalWebViewActivity$PortalCaptureBridge { *; }
