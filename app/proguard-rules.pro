# WebView addJavascriptInterface 调用的方法名必须保留（R8/AGP 默认规则之外的显式保险）。
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
