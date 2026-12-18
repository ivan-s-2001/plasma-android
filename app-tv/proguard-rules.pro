# Project-specific R8 rules. Empty until a dependency requires keep rules.

# kotlinx.serialization: the official rules for the app's own @Serializable classes
# (https://github.com/Kotlin/kotlinx.serialization#android). Direct serializer() call
# sites already keep these members, but reflective or future lookups rely on the
# companions and $$serializer instances surviving R8.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class app.plasmatv.**$$serializer {
    *** STATIC_INSTANCE;
}
-keepclassmembers,includedescriptorclasses class app.plasmatv.** {
    *** Companion;
}
-keepclasseswithmembers,includedescriptorclasses class app.plasmatv.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# The embedded torrent engine (nuvio-engine AAR) binds by stable JNI names and
# instantiates its payload classes from native code. Its own consumer rules
# (proguard.txt inside the AAR) already cover this surface; nothing extra is needed
# here, and the release smoke check (tools/check-release-smoke.py) fails the build
# output if that surface ever gets stripped.

# The embedded torrent engine (nuvio-engine AAR) failed on the owner's release build on
# every torrent while the debug build worked on the same TV. The AAR ships consumer rules
# for its JNI surface; this belt-and-braces rule keeps the whole pinned engine API — every
# class native code can reach by name (AIDL parcelables, callbacks, fields) — so no R8 edge
# can strip it in the field. The AAR is pinned by SHA-256 and its class surface is tiny.
-keep class com.nuvio.engine.** { *; }

# Ktor's optional IntelliJ debugger detector catches Throwable when Android has no JMX.
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean

# MKV SeekHead and damaged Cues recovery are tied to these Media3 1.11.1 members.
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor {
    long cuesContentPosition;
    boolean inCuesElement;
    boolean sentSeekMap;
    long seekPositionAfterBuildingCues;
    void endMasterElement(int);
}

# JNI entry points reside in the locally compiled NextLib wrapper.
-keep class io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary {
    native <methods>;
}
