package com.yogesh.jarvis.features

import android.content.Context

object JarvisCrashGuard {
    private const val PREFS = "jarvis_crash_guard"
    private const val KEY_LAST = "last_crash"
    private var installed = false
    @Volatile var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        if (installed) return
        installed = true
        val appCtx = context.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = throwable.stackTrace.take(5)
                    .joinToString("\n") { "at ${it.className}.${it.methodName}:${it.lineNumber}" }
                val msg = "${throwable.javaClass.simpleName}: ${throwable.message}\n$trace"
                appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST, msg).commit()
            } catch (_: Throwable) {}
            prev?.uncaughtException(thread, throwable)
        }
    }

    fun getLastCrash(context: Context): String {
        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST, "") ?: ""
    }

    fun clearLastCrash(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_LAST).apply()
    }
}
