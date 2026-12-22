package io.github.vc68.wpchanger.ui

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.core.SettingsCategory
import io.github.vc68.wpchanger.databinding.ItemCategoryCardBinding
import io.github.vc68.wpchanger.util.ThumbLoader

data class CategoryCardModel(
    val category: SettingsCategory,
    val title: String,
    val status: String,
    val badge: String?,
    val previewUri: Uri?,
    val rotating: Boolean,
    val independent: Boolean,
    val showSwitch: Boolean
)

class CategoryCardAdapter(
    private val onClick: (SettingsCategory) -> Unit,
    private val onIndependentChanged: (SettingsCategory, Boolean) -> Unit
) : RecyclerView.Adapter<CategoryCardAdapter.Holder>() {

    private var items: List<CategoryCardModel> = emptyList()

    fun submit(newItems: List<CategoryCardModel>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemCategoryCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    inner class Holder(private val b: ItemCategoryCardBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: CategoryCardModel) {
            val ctx = b.root.context
            b.tvTitle.text = m.title
            b.tvStatus.text = m.status
            if (m.badge != null) {
                b.tvBadge.text = m.badge
                b.tvBadge.visibility = View.VISIBLE
            } else {
                b.tvBadge.visibility = View.GONE
            }
            b.ivModeIcon.setImageResource(if (m.rotating) R.drawable.ic_rotate else R.drawable.ic_image)
            b.swIndependent.visibility = if (m.showSwitch) View.VISIBLE else View.GONE
            b.swIndependent.setOnCheckedChangeListener(null)
            b.swIndependent.isChecked = m.independent
            b.swIndependent.setOnCheckedChangeListener { _, checked -> onIndependentChanged(m.category, checked) }
            b.root.contentDescription = ctx.getString(R.string.category_card_desc, m.title)
            b.root.setOnClickListener { onClick(m.category) }

            val uri = m.previewUri
            if (uri == null) {
                b.ivPreview.tag = null
                b.ivPreview.setImageDrawable(null)
            } else {
                ThumbLoader.load(b.ivPreview, uri, 480)
            }
        }
    }
}
