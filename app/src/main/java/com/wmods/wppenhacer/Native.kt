package com.wmods.wppenhacer

import android.util.Log

object Native {

    private const val TAG = "Native"

    init {
        try {
            System.loadLibrary("wppenhacer")
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to load wppenhacer", e)
        }
    }

    /**
     * Returns the root/system shell command template for [id], kept out of the DEX string pool.
     * Templates carry `@1@`, `@2@` ... placeholders filled by
     * [com.wmods.wppenhacer.xposed.utils.RootCmds].
     */
    external fun rs(id: Int): String
}
