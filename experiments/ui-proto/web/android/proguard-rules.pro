# R8 не должен переименовывать/удалять методы JS-моста с @JavascriptInterface.
-keepclassmembers class app.plasmatv.proto.web.ProtoBridge {
    @android.webkit.JavascriptInterface <methods>;
}