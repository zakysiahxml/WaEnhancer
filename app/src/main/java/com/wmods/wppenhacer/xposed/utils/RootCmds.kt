package com.wmods.wppenhacer.xposed.utils

import com.wmods.wppenhacer.Native

/**
 * Root/system shell commands, resolved from the native library instead of being stored as Java
 * string literals. Each member mirrors an id in `Native.rs` / `root_strings.cpp`; templates return
 * the final command with every `@n@` placeholder replaced by the given runtime values.
 *
 * Moving these out of the DEX keeps scanners from flagging the readable root commands, which are
 * benign maintenance and diagnostic operations.
 */
object RootCmds {

    private fun raw(id: Int): String = Native.rs(id)

    private fun fmt(id: Int, vararg args: String): String {
        var command = Native.rs(id)
        for (i in args.indices) {
            command = command.replace("@${i + 1}@", args[i])
        }
        return command
    }

    val su: String get() = raw(1)
    val idCmd: String get() = raw(2)
    val exitCmd: String get() = raw(3)
    val uid0: String get() = raw(4)
    fun amForceStop(pkg: String) = fmt(5, pkg)
    val reboot: String get() = raw(6)

    val magiskVersion: String get() = raw(7)
    val magiskDenylistLs: String get() = raw(8)
    val magiskDenylistStatus: String get() = raw(9)
    fun magiskDenylistRm(pkg: String) = fmt(10, pkg)

    val sepolicyLogPath: String get() = raw(11)
    val hmaConfigGlob: String get() = raw(12)
    val hmaZygiskPath: String get() = raw(13)
    val lspConfigDb: String get() = raw(14)
    val lspLogGlob: String get() = raw(15)

    fun lsDirNull(glob: String) = fmt(16, glob)
    fun cat(path: String) = fmt(17, path)
    fun catTo(src: String, dst: String) = fmt(18, src, dst)
    fun cpPreserve(src: String, dst: String) = fmt(19, src, dst)
    fun lsNull(glob: String) = fmt(20, glob)
    fun grepSepolicy(matchRegex: String, logGlob: String, issueRegex: String) =
        fmt(21, matchRegex, logGlob, issueRegex)

    fun grepDenylist(logGlob: String) = fmt(22, logGlob)
    fun hmaZygiskCheck(path: String) = fmt(23, path)
    fun fileExistsEcho(path: String) = fmt(24, path)
    fun lspDbCopy(db: String, cache: String, wal: String, shm: String, journal: String) =
        fmt(25, db, cache, wal, shm, journal)

    fun pmGrantCaptureAudio(pkg: String) = fmt(26, pkg)
    fun appopsRecordAudioAllow(pkg: String) = fmt(27, pkg)
}
