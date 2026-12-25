-keep class com.youtubelite.app.nativebridge.** { *; }
-keep class com.youtubelite.app.voice.VoiceBridge { *; }

# The published app writes nothing to the log of the phone: the libraries log addresses and errors that other apps with
# access to the log, and bug reports, could show.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int println(...);
}
