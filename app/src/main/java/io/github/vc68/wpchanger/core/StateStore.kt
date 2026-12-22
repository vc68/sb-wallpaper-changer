package io.github.vc68.wpchanger.core

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Per-category rotation state (image index, timestamps, last shown images). */
data class CategoryState(
    val imageIndex: Int = 0,
    val lastChangedTimestamp: Long = 0L,
    val randomSeed: Long = 0L,
    val latestImage: String? = null,
    val latestName: String? = null,
    val previousImage: String? = null,
    val previousName: String? = null
)

class StateStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)

    fun read(category: SettingsCategory): CategoryState {
        val p = category.name
        return CategoryState(
            imageIndex = prefs.getInt("image_index_$p", 0),
            lastChangedTimestamp = prefs.getLong("last_changed_$p", 0L),
            randomSeed = prefs.getLong("random_seed_$p", 0L),
            latestImage = prefs.getString("latest_image_$p", null),
            latestName = prefs.getString("latest_name_$p", null),
            previousImage = prefs.getString("previous_image_$p", null),
            previousName = prefs.getString("previous_name_$p", null)
        )
    }

    fun write(category: SettingsCategory, state: CategoryState) {
        val p = category.name
        prefs.edit {
            putInt("image_index_$p", state.imageIndex)
            putLong("last_changed_$p", state.lastChangedTimestamp)
            putLong("random_seed_$p", state.randomSeed)
            putString("latest_image_$p", state.latestImage)
            putString("latest_name_$p", state.latestName)
            putString("previous_image_$p", state.previousImage)
            putString("previous_name_$p", state.previousName)
        }
    }

    fun clearAll() = prefs.edit { clear() }

    companion object {
        const val PREFS_STATE = "state"
    }
}
