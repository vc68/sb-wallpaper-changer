package io.github.vc68.wpchanger.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.databinding.ItemChoiceBinding

data class ChoiceItem(val title: String, val desc: String? = null)

object Dialogs {

    fun showChoice(
        context: Context,
        title: String,
        items: List<ChoiceItem>,
        checked: Int,
        onSelect: (Int) -> Unit
    ) {
        val inflater = LayoutInflater.from(context)
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = items.size
            override fun getItem(position: Int): Any = items[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val b = ItemChoiceBinding.inflate(inflater, parent, false)
                val item = items[position]
                b.choiceTitle.text = item.title
                if (!item.desc.isNullOrEmpty()) {
                    b.choiceDesc.text = item.desc
                    b.choiceDesc.visibility = View.VISIBLE
                } else {
                    b.choiceDesc.visibility = View.GONE
                }
                b.choiceCheck.visibility = if (position == checked) View.VISIBLE else View.INVISIBLE
                return b.root
            }
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setAdapter(adapter, null)
            .create()
        dialog.setOnShowListener {
            dialog.listView.setOnItemClickListener { _, _, position, _ ->
                onSelect(position)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    fun showMessage(context: Context, title: String, message: String) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    fun showConfirm(
        context: Context,
        title: String,
        message: String,
        positive: String,
        onConfirm: () -> Unit
    ) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(positive) { _, _ -> onConfirm() }
            .show()
    }
}
