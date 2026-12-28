// Root/system shell command templates, kept out of the DEX string pool.
//
// Each id matches a member in RootCmds.kt. Templates carry @1@, @2@ ...
// placeholders that RootCmds fills with the runtime values; a placeholder may
// repeat and every occurrence is replaced.

#include <jni.h>

extern "C" JNIEXPORT jstring JNICALL
Java_com_wmods_wppenhacer_Native_rs(JNIEnv *env, jobject, jint id) {
    switch (id) {
        // Root / shell basics
        case 1: return env->NewStringUTF("su");
        case 2: return env->NewStringUTF("id\n");
        case 3: return env->NewStringUTF("exit\n");
        case 4: return env->NewStringUTF("uid=0");
        case 5: return env->NewStringUTF("am force-stop @1@");
        case 6: return env->NewStringUTF("am start -a android.intent.action.REBOOT || svc power reboot");

        // Magisk
        case 7: return env->NewStringUTF("magisk -v 2>/dev/null");
        case 8: return env->NewStringUTF("magisk --denylist ls");
        case 9: return env->NewStringUTF("magisk --denylist status");
        case 10: return env->NewStringUTF("magisk --denylist rm @1@");

        // Diagnostic paths & globs
        case 11: return env->NewStringUTF("/data/adb/lspd/log/verbose*.log");
        case 12: return env->NewStringUTF("/data/misc/hide_my_applist*/config.json");
        case 13: return env->NewStringUTF("/data/adb/modules/hma_oss_zygisk");
        case 14: return env->NewStringUTF("/data/adb/lspd/config/modules_config.db");
        case 15: return env->NewStringUTF("/data/adb/lspd/log/*.log");

        // Diagnostic shell commands
        case 16: return env->NewStringUTF("ls -d @1@ 2>/dev/null");
        case 17: return env->NewStringUTF("cat @1@");
        case 18: return env->NewStringUTF("cat @1@ > @2@");
        case 19: return env->NewStringUTF("cp -p @1@ @2@");
        case 20: return env->NewStringUTF("ls @1@ 2>/dev/null");
        case 21: return env->NewStringUTF("grep -ihE '@1@' @2@ 2>/dev/null | grep -iE '@3@' | head -n 1");
        case 22: return env->NewStringUTF("grep -hF 'is on the denylist' @1@ 2>/dev/null | grep -F 'com.whatsapp' | tail -n 200");
        case 23: return env->NewStringUTF("[ -d @1@ ] && [ ! -f @1@/disable ] && echo active");
        case 24: return env->NewStringUTF("[ -f @1@ ] && echo exists");
        case 25: return env->NewStringUTF("cp @1@ @2@ && cp @1@-wal @3@ 2>/dev/null; cp @1@-shm @4@ 2>/dev/null; cp @1@-journal @5@ 2>/dev/null; chmod 777 @2@ @3@ @4@ @5@ 2>/dev/null");

        // Call recording root permissions
        case 26: return env->NewStringUTF("pm grant @1@ android.permission.CAPTURE_AUDIO_OUTPUT");
        case 27: return env->NewStringUTF("appops set @1@ RECORD_AUDIO allow");

        default: return env->NewStringUTF("");
    }
}
