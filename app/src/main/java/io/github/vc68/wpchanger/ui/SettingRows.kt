package io.github.vc68.wpchanger.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import io.github.vc68.wpchanger.databinding.ItemSettingRowBinding
import io.github.vc68.wpchanger.databinding.ItemSliderRowBinding

/** Builders for the setting rows used on the home and category screens. */
object SettingRows {

    fun clear(container: LinearLayout) {
        container.removeAllViews()
    }

    fun divider(container: LinearLayout) {
        val ctx = container.context
        val density = ctx.resources.displayMetrics.density
        val v = View(ctx)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * density + 0.5f).toInt())
        lp.marginStart = (16 * density).toInt()
        lp.topMargin = (3 * density).toInt()
        lp.bottomMargin = (3 * density).toInt()
        v.layoutParams = lp
        v.setBackgroundColor(
            MaterialColors.getColor(
                ctx,
                com.google.android.material.R.attr.colorOutlineVariant,
                Color.LTGRAY
            )
        )
        container.addView(v)
    }

    fun addSwitch(
        container: LinearLayout,
        title: String,
        summary: String?,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): MaterialSwitch {
        val b = ItemSettingRowBinding.inflate(LayoutInflater.from(container.context), container, false)
        b.rowTitle.text = title
        if (!summary.isNullOrEmpty()) {
            b.rowSummary.text = summary
            b.rowSummary.visibility = View.VISIBLE
        }
        b.rowSwitch.visibility = View.VISIBLE
        b.rowSwitch.isChecked = checked
        b.rowSwitch.setOnCheckedChangeListener { _, value -> onChange(value) }
        b.root.setOnClickListener { b.rowSwitch.toggle() }
        container.addView(b.root)
        return b.rowSwitch
    }

    fun addNav(
        container: LinearLayout,
        title: String,
        summary: String? = null,
        value: String? = null,
        colorDot: Int? = null,
        showChevron: Boolean = true,
        onClick: () -> Unit
    ): View {
        val b = ItemSettingRowBinding.inflate(LayoutInflater.from(container.context), container, false)
        b.rowTitle.text = title
        if (!summary.isNullOrEmpty()) {
            b.rowSummary.text = summary
            b.rowSummary.visibility = View.VISIBLE
        }
        if (!value.isNullOrEmpty()) {
            b.rowValue.text = value
            b.rowValue.visibility = View.VISIBLE
        }
        if (colorDot != null) {
            b.rowColorDot.visibility = View.VISIBLE
            b.rowColorDot.backgroundTintList = ColorStateList.valueOf(colorDot)
        }
        if (showChevron) b.rowChevron.visibility = View.VISIBLE
        b.root.setOnClickListener { onClick() }
        container.addView(b.root)
        return b.root
    }

    fun addSlider(
        container: LinearLayout,
        title: String,
        value: Int,
        onChange: (Int) -> Unit
    ): ItemSliderRowBinding {
        val b = ItemSliderRowBinding.inflate(LayoutInflater.from(container.context), container, false)
        b.sliderTitle.text = title
        b.sliderValue.text = "$value%"
        b.slider.value = value.coerceIn(0, 100).toFloat()
        b.slider.addOnChangeListener { _, v, fromUser ->
            if (fromUser) {
                b.sliderValue.text = "${v.toInt()}%"
                onChange(v.toInt())
            }
        }
        container.addView(b.root)
        return b
    }
}
