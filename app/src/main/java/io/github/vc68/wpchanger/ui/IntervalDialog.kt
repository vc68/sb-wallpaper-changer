package io.github.vc68.wpchanger.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.core.Settings
import io.github.vc68.wpchanger.databinding.DialogIntervalBinding

object IntervalDialog {

    fun show(context: Context, currentSeconds: Int, onSelected: (Int) -> Unit) {
        val dialog = BottomSheetDialog(context)
        val b = DialogIntervalBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(b.root)

        b.tvIntervalSummary.text = context.intervalSummary(currentSeconds)
        b.tvIntervalHelper.text = context.getString(
            R.string.interval_helper,
            Settings.MIN_INTERVAL_SECONDS,
            Settings.MAX_INTERVAL_SECONDS
        )
        b.etInterval.setText(currentSeconds.toString())
        b.etInterval.setSelection(b.etInterval.text?.length ?: 0)
        b.tilInterval.setEndIconOnClickListener(null)

        for ((seconds, labelRes) in INTERVAL_PRESETS) {
            val chip = Chip(context)
            chip.id = View.generateViewId()
            chip.text = context.getString(labelRes)
            chip.isCheckable = true
            chip.isChecked = seconds == currentSeconds
            chip.setOnClickListener {
                b.etInterval.setText(seconds.toString())
                b.etInterval.setSelection(b.etInterval.text?.length ?: 0)
                b.tilInterval.error = null
            }
            b.chipGroup.addView(chip)
        }

        b.btnIntervalCancel.setOnClickListener { dialog.dismiss() }
        b.btnIntervalOk.setOnClickListener {
            val value = b.etInterval.text?.toString()?.trim()?.toIntOrNull()
            if (value == null || value < Settings.MIN_INTERVAL_SECONDS || value > Settings.MAX_INTERVAL_SECONDS) {
                b.tilInterval.error = context.getString(
                    R.string.interval_invalid,
                    Settings.MIN_INTERVAL_SECONDS,
                    Settings.MAX_INTERVAL_SECONDS
                )
                return@setOnClickListener
            }
            onSelected(value)
            dialog.dismiss()
        }
        dialog.show()
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
    }
}
