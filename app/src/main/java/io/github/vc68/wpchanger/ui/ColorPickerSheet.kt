package io.github.vc68.wpchanger.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.databinding.DialogColorPickerBinding

object ColorPickerSheet {

    private val PRESETS = intArrayOf(
        0x000000, 0x1F2937, 0xFFFFFF, 0x9CA3AF, 0xEF4444,
        0xF97316, 0xF59E0B, 0xFACC15, 0x84CC16, 0x22C55E,
        0x14B8A6, 0x06B6D4, 0x3B82F6, 0x4F46E5, 0x8B5CF6,
        0xEC4899, 0x92400E, 0x1E3A8A, 0xF5F0DC, 0x38BDF8
    )

    fun show(
        context: Context,
        title: String,
        initialColor: Int,
        allowAlpha: Boolean,
        onPicked: (Int) -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val b = DialogColorPickerBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(b.root)

        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()

        b.tvColorTitle.text = title
        b.alphaGroup.visibility = if (allowAlpha) View.VISIBLE else View.GONE

        var alpha = if (allowAlpha) ((initialColor ushr 24) and 0xFF) else 255
        var rgb = initialColor and 0xFFFFFF
        val swatches = ArrayList<Pair<View, ImageView>>()

        fun currentColor(): Int = if (allowAlpha) ((alpha shl 24) or rgb) else (0xFF000000.toInt() or rgb)

        fun updatePreview() {
            val color = if (allowAlpha) currentColor() else (0xFF000000.toInt() or rgb)
            b.vColorPreview.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16 * density
                setColor(color)
                setStroke(dp(1), 0x33888888)
            }
            if (allowAlpha) {
                b.tvAlphaValue.text = "${alpha * 100 / 255}%"
                val target = alpha.toFloat().coerceIn(0f, 255f)
                if (b.sliderAlpha.value != target) b.sliderAlpha.value = target
            }
            swatches.forEachIndexed { index, (_, check) ->
                check.visibility = if (PRESETS[index] == rgb) View.VISIBLE else View.GONE
            }
        }

        val columns = 5
        for ((index, color) in PRESETS.withIndex()) {
            val cell = FrameLayout(context)
            val circle = View(context)
            circle.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF000000.toInt() or color)
                setStroke(dp(1), 0x33888888)
            }
            cell.addView(circle, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            val check = ImageView(context)
            check.setImageResource(R.drawable.ic_check)
            check.setColorFilter(if (isDarkColor(color)) Color.WHITE else Color.BLACK)
            cell.addView(check, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            val row = index / columns
            val col = index % columns
            cell.layoutParams = GridLayout.LayoutParams(GridLayout.spec(row), GridLayout.spec(col, 1f)).apply {
                width = 0
                height = dp(52)
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
            cell.setOnClickListener {
                rgb = color
                updatePreview()
            }
            b.gridColors.addView(cell)
            swatches.add(cell to check)
        }

        if (allowAlpha) {
            b.sliderAlpha.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    alpha = value.toInt().coerceIn(0, 255)
                    updatePreview()
                }
            }
        }

        b.btnColorDone.setOnClickListener {
            onPicked(currentColor())
            dialog.dismiss()
        }
        updatePreview()
        dialog.show()
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
    }
}
