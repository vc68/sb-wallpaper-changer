package io.github.vc68.wpchanger.wallpaper

import android.graphics.Bitmap
import android.graphics.Color
import io.github.vc68.wpchanger.core.Interpolation

/** Immutable description of one frame for the GL renderer. */
data class Frame(
    val bitmap: Bitmap? = null,
    val alpha: Float = 1f,
    val backgroundColor: Int = Color.BLACK,
    val offset: Float = 0.5f,
    val fixed: Boolean = false,
    val excludeStatusBar: Boolean = false,
    val excludeNavBar: Boolean = false,
    val interpolation: Interpolation = Interpolation.LINEAR,
    val statusBarHeight: Int = 0,
    val navBarHeight: Int = 0
)
