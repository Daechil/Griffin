# Griffin-only R8 optimization rules (kept separate from upstream proguard-rules.pro
# to keep upstream BitChord merges conflict-free).
#
# Mirrors the release-only logging shutdown already performed at runtime in
# BitChordApplication (Media3 LOG_LEVEL_OFF, java.util.logging Level.OFF, and
# SLF4J NOP logger) so R8 strips dead log calls and argument string builders at
# compile time on playback and networking hot paths.

-assumenosideeffects class androidx.media3.common.util.Log {
    public static void d(...);
    public static void i(...);
    public static void w(...);
    public static void e(...);
}

-assumenosideeffects class java.util.logging.Logger {
    public void finest(...);
    public void finer(...);
    public void fine(...);
    public void config(...);
    public void info(...);
}

-assumenosideeffects interface org.slf4j.Logger {
    public void trace(...);
    public void debug(...);
}
