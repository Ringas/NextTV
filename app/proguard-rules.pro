# Keep XML/manifest entry points through the standard Android optimizer rules.
-keepattributes Signature,InnerClasses,EnclosingMethod
# Lets R8 merge and inline across package boundaries. The app has no reflective
# field access outside the explicitly kept JLayer/Prefs entry points.
-allowaccessmodification

# Diagnostics are exposed through `dumpsys activity`, not logcat. Strip hot-path
# info/debug logging (including its string formatting) from release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# SharedPreferences retains listeners weakly; do not inline away the owner reference.
-keepclassmembers class com.nexttv.core.data.Prefs {
    android.content.SharedPreferences$OnSharedPreferenceChangeListener motionListener;
}

# JLayer resolves its bundled decoder tables relative to this class's package.
-keep class javazoom.jl.decoder.JavaLayerUtils {
    public static java.io.InputStream getResourceAsStream(java.lang.String);
}
