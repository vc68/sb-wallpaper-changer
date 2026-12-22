package io.github.vc68.wpchanger.ui

import android.content.Context
import android.graphics.Color
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.core.Effect
import io.github.vc68.wpchanger.core.Interpolation
import io.github.vc68.wpchanger.core.Order
import io.github.vc68.wpchanger.core.ResizeMethod
import io.github.vc68.wpchanger.core.Settings
import io.github.vc68.wpchanger.core.SettingsCategory

fun Context.categoryName(category: SettingsCategory): String = getString(
    when (category) {
        SettingsCategory.PORTRAIT -> R.string.cat_portrait
        SettingsCategory.LANDSCAPE -> R.string.cat_landscape
        SettingsCategory.LOCK_PORTRAIT -> R.string.cat_lock_portrait
        SettingsCategory.LOCK_LANDSCAPE -> R.string.cat_lock_landscape
    }
)

fun Context.resizeLabel(method: ResizeMethod): String = getString(
    when (method) {
        ResizeMethod.HEIGHT -> R.string.resize_height
        ResizeMethod.WIDTH -> R.string.resize_width
        ResizeMethod.ENTIRE -> R.string.resize_entire
        ResizeMethod.NO_BORDERS -> R.string.resize_no_borders
    }
)

fun Context.resizeDesc(method: ResizeMethod): String = getString(
    when (method) {
        ResizeMethod.HEIGHT -> R.string.resize_height_desc
        ResizeMethod.WIDTH -> R.string.resize_width_desc
        ResizeMethod.ENTIRE -> R.string.resize_entire_desc
        ResizeMethod.NO_BORDERS -> R.string.resize_no_borders_desc
    }
)

fun Context.orderLabel(order: Order): String = getString(
    when (order) {
        Order.NORMAL -> R.string.order_normal
        Order.SHUFFLE -> R.string.order_shuffle
        Order.RANDOM -> R.string.order_random
    }
)

fun Context.orderDesc(order: Order): String = getString(
    when (order) {
        Order.NORMAL -> R.string.order_normal_desc
        Order.SHUFFLE -> R.string.order_shuffle_desc
        Order.RANDOM -> R.string.order_random_desc
    }
)

fun Context.effectLabel(effect: Effect): String = getString(
    when (effect) {
        Effect.NONE -> R.string.effect_none
        Effect.FADE_BLACK -> R.string.effect_fade_black
        Effect.FADE_BLACK_FAST -> R.string.effect_fade_black_fast
        Effect.FADE_BORDER_COLOR -> R.string.effect_fade_border_color
        Effect.FADE_BORDER_COLOR_FAST -> R.string.effect_fade_border_color_fast
    }
)

fun Context.effectDesc(effect: Effect): String = getString(
    when (effect) {
        Effect.NONE -> R.string.effect_none_desc
        Effect.FADE_BLACK -> R.string.effect_fade_black_desc
        Effect.FADE_BLACK_FAST -> R.string.effect_fade_black_fast_desc
        Effect.FADE_BORDER_COLOR -> R.string.effect_fade_border_color_desc
        Effect.FADE_BORDER_COLOR_FAST -> R.string.effect_fade_border_color_fast_desc
    }
)

fun Context.interpolationLabel(mode: Interpolation): String = getString(
    when (mode) {
        Interpolation.LINEAR -> R.string.interpolation_linear
        Interpolation.NEAREST -> R.string.interpolation_nearest
        Interpolation.AUTO -> R.string.interpolation_auto
    }
)

fun Context.interpolationDesc(mode: Interpolation): String = getString(
    when (mode) {
        Interpolation.LINEAR -> R.string.interpolation_linear_desc
        Interpolation.NEAREST -> R.string.interpolation_nearest_desc
        Interpolation.AUTO -> R.string.interpolation_auto_desc
    }
)

fun Context.intervalSummary(seconds: Int): String = when {
    seconds % 3600 == 0 -> getString(R.string.interval_summary_hours, seconds / 3600)
    seconds % 60 == 0 -> getString(R.string.interval_summary_minutes, seconds / 60)
    else -> getString(R.string.interval_summary_seconds, seconds)
}

fun hexColor(color: Int): String = String.format("#%06X", color and 0xFFFFFF)

fun isDarkColor(color: Int): Boolean {
    val r = Color.red(color)
    val g = Color.green(color)
    val b = Color.blue(color)
    return (r * 299 + g * 587 + b * 114) / 1000 < 140
}

/** Default interval presets (seconds, string res). */
val INTERVAL_PRESETS: List<Pair<Int, Int>> = listOf(
    30 to R.string.interval_preset_30s,
    60 to R.string.interval_preset_1m,
    300 to R.string.interval_preset_5m,
    900 to R.string.interval_preset_15m,
    1800 to R.string.interval_preset_30m,
    3600 to R.string.interval_preset_1h,
    21600 to R.string.interval_preset_6h,
    86400 to R.string.interval_preset_1d
)

fun intervalPresets(): List<Int> = INTERVAL_PRESETS.map { it.first }

@Suppress("unused")
private val ignored = Settings.DEFAULT_INTERVAL_SECONDS
