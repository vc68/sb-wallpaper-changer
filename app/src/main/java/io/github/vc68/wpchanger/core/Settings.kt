package io.github.vc68.wpchanger.core

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import androidx.core.content.edit

enum class SettingsCategory {
    PORTRAIT,
    LANDSCAPE,
    LOCK_PORTRAIT,
    LOCK_LANDSCAPE;

    val isLock: Boolean
        get() = this == LOCK_PORTRAIT || this == LOCK_LANDSCAPE

    /** Category that is used when this category is not enabled independently. */
    val fallback: SettingsCategory
        get() = when (this) {
            PORTRAIT -> PORTRAIT
            LANDSCAPE -> PORTRAIT
            LOCK_PORTRAIT -> PORTRAIT
            LOCK_LANDSCAPE -> LOCK_PORTRAIT
        }

    companion object {
        fun fromName(name: String?): SettingsCategory =
            entries.firstOrNull { it.name == name } ?: PORTRAIT
    }
}

enum class Order { NORMAL, SHUFFLE, RANDOM }

enum class Effect(val fast: Boolean) {
    NONE(false),
    FADE_BLACK(false),
    FADE_BLACK_FAST(true),
    FADE_BORDER_COLOR(false),
    FADE_BORDER_COLOR_FAST(true);

    val isFadeBlack: Boolean get() = this == FADE_BLACK || this == FADE_BLACK_FAST
}

enum class ResizeMethod { HEIGHT, WIDTH, ENTIRE, NO_BORDERS }

enum class Interpolation { LINEAR, NEAREST, AUTO }

enum class SourceType { IMAGE, TREE }

data class ImageSourceRef(val type: SourceType, val uri: String) {
    fun encode(): String = "${type.name}|$uri"

    companion object {
        fun decode(value: String): ImageSourceRef? {
            val idx = value.indexOf('|')
            if (idx <= 0) return null
            val type = runCatching { SourceType.valueOf(value.substring(0, idx)) }.getOrNull() ?: return null
            val uri = value.substring(idx + 1)
            if (uri.isEmpty()) return null
            return ImageSourceRef(type, uri)
        }
    }
}

data class CategorySettings(
    val category: SettingsCategory,
    val changerEnabled: Boolean = false,
    val imageFixed: Boolean = false,
    val resizeMethod: ResizeMethod = ResizeMethod.HEIGHT,
    val borderColor: Int = Color.BLACK,
    val overlayEnabled: Boolean = false,
    val overlayColor: Int = 0x99000000.toInt(),
    val singleSourceUri: String? = null,
    val singleName: String? = null,
    val singleOrientation: Int = 0,
    val multiSources: List<ImageSourceRef> = emptyList()
) {
    val hasSingleImage: Boolean get() = !singleSourceUri.isNullOrEmpty()
}

data class Settings(
    val triggerLock: Boolean = false,
    val triggerRotation: Boolean = false,
    val triggerTimer: Boolean = false,
    val triggerDoubleTap: Boolean = false,
    val intervalSeconds: Int = DEFAULT_INTERVAL_SECONDS,
    val effect: Effect = Effect.NONE,
    val effectOnUnlock: Boolean = false,
    val order: Order = Order.NORMAL,
    val includeSubDirectories: Boolean = false,
    val useLowRes: Boolean = false,
    val use16BitColor: Boolean = false,
    val reduceMaxTextureSize: Boolean = false,
    val excludeStatusBar: Boolean = false,
    val excludeNavBar: Boolean = false,
    val interpolation: Interpolation = Interpolation.LINEAR,
    private val categoryEnabled: Map<SettingsCategory, Boolean> = emptyMap(),
    private val categories: Map<SettingsCategory, CategorySettings> = emptyMap()
) {
    fun isCategoryEnabled(category: SettingsCategory): Boolean =
        if (category == SettingsCategory.PORTRAIT) true else categoryEnabled[category] == true

    fun category(category: SettingsCategory): CategorySettings =
        categories[category] ?: CategorySettings(category)

    companion object {
        const val DEFAULT_INTERVAL_SECONDS = 60
        const val MIN_INTERVAL_SECONDS = 5
        const val MAX_INTERVAL_SECONDS = 100000
    }
}

class SettingsStore(context: Context) {
    private val app = context.applicationContext
    private val common: SharedPreferences = app.getSharedPreferences(PREFS_COMMON, Context.MODE_PRIVATE)

    fun categoryPrefs(category: SettingsCategory): SharedPreferences =
        app.getSharedPreferences("category_${category.name}", Context.MODE_PRIVATE)

    fun watchedPrefs(): List<SharedPreferences> =
        listOf(common) + SettingsCategory.entries.map { categoryPrefs(it) }

    fun load(): Settings {
        val categories = SettingsCategory.entries.associateWith { readCategory(it) }
        val enabled = SettingsCategory.entries.associateWith { common.getBoolean("enable_category_${it.name}", false) }
        return Settings(
            triggerLock = common.getBoolean(KEY_TRIGGER_LOCK, false),
            triggerRotation = common.getBoolean(KEY_TRIGGER_ROTATION, false),
            triggerTimer = common.getBoolean(KEY_TRIGGER_TIMER, false),
            triggerDoubleTap = common.getBoolean(KEY_TRIGGER_DOUBLE_TAP, false),
            intervalSeconds = common.getInt(KEY_INTERVAL, Settings.DEFAULT_INTERVAL_SECONDS)
                .coerceIn(Settings.MIN_INTERVAL_SECONDS, Settings.MAX_INTERVAL_SECONDS),
            effect = enumOrDefault(common.getString(KEY_EFFECT, null), Effect.NONE),
            effectOnUnlock = common.getBoolean(KEY_EFFECT_ON_UNLOCK, false),
            order = enumOrDefault(common.getString(KEY_ORDER, null), Order.NORMAL),
            includeSubDirectories = common.getBoolean(KEY_INCLUDE_SUB_DIRS, false),
            useLowRes = common.getBoolean(KEY_LOW_RES, false),
            use16BitColor = common.getBoolean(KEY_16BIT, false),
            reduceMaxTextureSize = common.getBoolean(KEY_REDUCE_TEXTURE, false),
            excludeStatusBar = common.getBoolean(KEY_EXCLUDE_STATUS_BAR, false),
            excludeNavBar = common.getBoolean(KEY_EXCLUDE_NAV_BAR, false),
            interpolation = enumOrDefault(common.getString(KEY_INTERPOLATION, null), Interpolation.LINEAR),
            categoryEnabled = enabled,
            categories = categories
        )
    }

    private fun readCategory(category: SettingsCategory): CategorySettings {
        val p = categoryPrefs(category)
        val sources = (p.getString(KEY_MULTI_SOURCES, null) ?: "")
            .split('\n')
            .mapNotNull { ImageSourceRef.decode(it.trim()) }
        return CategorySettings(
            category = category,
            changerEnabled = p.getBoolean(KEY_CHANGER_ENABLED, false),
            imageFixed = p.getBoolean(KEY_IMAGE_FIXED, false),
            resizeMethod = enumOrDefault(p.getString(KEY_RESIZE_METHOD, null), ResizeMethod.HEIGHT),
            borderColor = p.getInt(KEY_BORDER_COLOR, Color.BLACK),
            overlayEnabled = p.getBoolean(KEY_OVERLAY_ENABLED, false),
            overlayColor = p.getInt(KEY_OVERLAY_COLOR, 0x99000000.toInt()),
            singleSourceUri = p.getString(KEY_SINGLE_URI, null),
            singleName = p.getString(KEY_SINGLE_NAME, null),
            singleOrientation = p.getInt(KEY_SINGLE_ORIENTATION, 0),
            multiSources = sources
        )
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T =
        if (name == null) default else runCatching { enumValueOf<T>(name) }.getOrDefault(default)

    // ---- common setters -------------------------------------------------

    fun setTriggerLock(value: Boolean) = common.edit { putBoolean(KEY_TRIGGER_LOCK, value) }
    fun setTriggerRotation(value: Boolean) = common.edit { putBoolean(KEY_TRIGGER_ROTATION, value) }
    fun setTriggerTimer(value: Boolean) = common.edit { putBoolean(KEY_TRIGGER_TIMER, value) }
    fun setTriggerDoubleTap(value: Boolean) = common.edit { putBoolean(KEY_TRIGGER_DOUBLE_TAP, value) }
    fun setIntervalSeconds(value: Int) = common.edit {
        putInt(KEY_INTERVAL, value.coerceIn(Settings.MIN_INTERVAL_SECONDS, Settings.MAX_INTERVAL_SECONDS))
    }
    fun setEffect(value: Effect) = common.edit { putString(KEY_EFFECT, value.name) }
    fun setEffectOnUnlock(value: Boolean) = common.edit { putBoolean(KEY_EFFECT_ON_UNLOCK, value) }
    fun setOrder(value: Order) = common.edit { putString(KEY_ORDER, value.name) }
    fun setIncludeSubDirectories(value: Boolean) = common.edit { putBoolean(KEY_INCLUDE_SUB_DIRS, value) }
    fun setUseLowRes(value: Boolean) = common.edit { putBoolean(KEY_LOW_RES, value) }
    fun setUse16BitColor(value: Boolean) = common.edit { putBoolean(KEY_16BIT, value) }
    fun setReduceMaxTextureSize(value: Boolean) = common.edit { putBoolean(KEY_REDUCE_TEXTURE, value) }
    fun setExcludeStatusBar(value: Boolean) = common.edit { putBoolean(KEY_EXCLUDE_STATUS_BAR, value) }
    fun setExcludeNavBar(value: Boolean) = common.edit { putBoolean(KEY_EXCLUDE_NAV_BAR, value) }
    fun setInterpolation(value: Interpolation) = common.edit { putString(KEY_INTERPOLATION, value.name) }
    fun setCategoryEnabled(category: SettingsCategory, value: Boolean) =
        common.edit { putBoolean("enable_category_${category.name}", value) }

    // ---- category setters ----------------------------------------------

    fun setChangerEnabled(category: SettingsCategory, value: Boolean) =
        categoryPrefs(category).edit { putBoolean(KEY_CHANGER_ENABLED, value) }

    fun setImageFixed(category: SettingsCategory, value: Boolean) =
        categoryPrefs(category).edit { putBoolean(KEY_IMAGE_FIXED, value) }

    fun setResizeMethod(category: SettingsCategory, value: ResizeMethod) =
        categoryPrefs(category).edit { putString(KEY_RESIZE_METHOD, value.name) }

    fun setBorderColor(category: SettingsCategory, value: Int) =
        categoryPrefs(category).edit { putInt(KEY_BORDER_COLOR, value or 0xFF000000.toInt()) }

    fun setOverlayEnabled(category: SettingsCategory, value: Boolean) =
        categoryPrefs(category).edit { putBoolean(KEY_OVERLAY_ENABLED, value) }

    fun setOverlayColor(category: SettingsCategory, value: Int) =
        categoryPrefs(category).edit { putInt(KEY_OVERLAY_COLOR, value) }

    fun setSingleImage(category: SettingsCategory, sourceUri: String, name: String, orientation: Int) =
        categoryPrefs(category).edit {
            putString(KEY_SINGLE_URI, sourceUri)
            putString(KEY_SINGLE_NAME, name)
            putInt(KEY_SINGLE_ORIENTATION, orientation)
        }

    fun clearSingleImage(category: SettingsCategory) = categoryPrefs(category).edit {
        remove(KEY_SINGLE_URI)
        remove(KEY_SINGLE_NAME)
        remove(KEY_SINGLE_ORIENTATION)
    }

    fun setMultiSources(category: SettingsCategory, sources: List<ImageSourceRef>) =
        categoryPrefs(category).edit {
            putString(KEY_MULTI_SOURCES, sources.joinToString("\n") { it.encode() })
        }

    companion object {
        const val PREFS_COMMON = "settings"
        const val KEY_TRIGGER_LOCK = "trigger_lock"
        const val KEY_TRIGGER_ROTATION = "trigger_rotation"
        const val KEY_TRIGGER_TIMER = "trigger_timer"
        const val KEY_TRIGGER_DOUBLE_TAP = "trigger_double_tap"
        const val KEY_INTERVAL = "interval_seconds"
        const val KEY_EFFECT = "effect"
        const val KEY_EFFECT_ON_UNLOCK = "effect_on_unlock"
        const val KEY_ORDER = "order"
        const val KEY_INCLUDE_SUB_DIRS = "include_sub_dirs"
        const val KEY_LOW_RES = "use_low_resolution"
        const val KEY_16BIT = "use_16bit_color"
        const val KEY_REDUCE_TEXTURE = "reduce_max_texture_size"
        const val KEY_EXCLUDE_STATUS_BAR = "exclude_status_bar"
        const val KEY_EXCLUDE_NAV_BAR = "exclude_navigation_bar"
        const val KEY_INTERPOLATION = "interpolation"
        const val KEY_CHANGER_ENABLED = "changer_enabled"
        const val KEY_IMAGE_FIXED = "image_fixed"
        const val KEY_RESIZE_METHOD = "resize_method"
        const val KEY_BORDER_COLOR = "border_color"
        const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        const val KEY_OVERLAY_COLOR = "overlay_color"
        const val KEY_SINGLE_URI = "single_source_uri"
        const val KEY_SINGLE_NAME = "single_name"
        const val KEY_SINGLE_ORIENTATION = "single_orientation"
        const val KEY_MULTI_SOURCES = "multi_sources"
    }
}
