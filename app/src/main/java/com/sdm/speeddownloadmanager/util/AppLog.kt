package com.sdm.speeddownloadmanager.util

import android.util.Log
import com.sdm.speeddownloadmanager.BuildConfig

/**
 * Utilitas logging terpusat yang menjaga agar log debug, URL privat, cookie sesi,
 * dan header autentikasi tidak tercetak ke Logcat pada build Release.
 */
object AppLog {

    const val DEFAULT_TAG = "SDM_DEBUG"

    fun d(tag: String = DEFAULT_TAG, message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(tag, message)
        }
    }

    fun i(tag: String = DEFAULT_TAG, message: String) {
        if (BuildConfig.DEBUG) {
            Log.i(tag, message)
        }
    }

    fun w(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            if (throwable != null) {
                Log.w(tag, message, throwable)
            } else {
                Log.w(tag, message)
            }
        }
    }

    fun e(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            if (throwable != null) {
                Log.e(tag, message, throwable)
            } else {
                Log.e(tag, message)
            }
        }
    }
}
