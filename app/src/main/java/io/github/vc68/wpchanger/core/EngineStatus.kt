package io.github.vc68.wpchanger.core

import android.content.Context
import androidx.core.content.edit

/**
 * Tracks whether the real (non-preview) wallpaper engine is currently alive.
 *
 * Some ROMs return null from WallpaperManager.getWallpaperInfo() even when a live
 * wallpaper is set, so the UI uses this heartbeat as a fallback.
 */
object EngineStatus {
    private const val PREFS = "engine_status"
    private const val KEY_RUNNING = "running"
    private const val KEY_LAST_SEEN = "last_seen"
    private const val STALE_MS = 90_000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setRunning(context: Context, running: Boolean) {
        prefs(context).edit {
            putBoolean(KEY_RUNNING, running)
            putLong(KEY_LAST_SEEN, System.currentTimeMillis())
        }
    }

    fun heartbeat(context: Context) {
        prefs(context).edit { putLong(KEY_LAST_SEEN, System.currentTimeMillis()) }
    }

    fun isAlive(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean(KEY_RUNNING, false)) return false
        return System.currentTimeMillis() - p.getLong(KEY_LAST_SEEN, 0L) < STALE_MS
    }
}
