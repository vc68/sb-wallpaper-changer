package io.github.vc68.wpchanger.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.core.CategorySettings
import io.github.vc68.wpchanger.core.ImageRepository
import io.github.vc68.wpchanger.core.ImageSourceRef
import io.github.vc68.wpchanger.core.ResizeMethod
import io.github.vc68.wpchanger.core.Settings
import io.github.vc68.wpchanger.core.SettingsCategory
import io.github.vc68.wpchanger.core.SettingsStore
import io.github.vc68.wpchanger.core.SourceType
import io.github.vc68.wpchanger.core.StateStore
import io.github.vc68.wpchanger.databinding.ActivityCategoryBinding
import io.github.vc68.wpchanger.databinding.ItemSourceRowBinding
import io.github.vc68.wpchanger.util.ThumbLoader
import io.github.vc68.wpchanger.wallpaper.WallpaperController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CategoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCategoryBinding
    private lateinit var store: SettingsStore
    private lateinit var stateStore: StateStore
    private lateinit var category: SettingsCategory
    private var settings: Settings = Settings()
    private var rendering = false
    private var previewJob: Job? = null
    private var previewGen = 0
    private var sourcesJob: Job? = null
    private var hasResolved = false
    private var resolvedCount = 0

    private val pickSingle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importSingle(uri)
    }
    private val pickImages = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) addImageSources(uris)
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addFolderSource(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        category = SettingsCategory.fromName(intent.getStringExtra(EXTRA_CATEGORY))
        binding = ActivityCategoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = SettingsStore(this)
        stateStore = StateStore(this)

        val baseTop = binding.appBarContainer.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.appBarContainer.updatePadding(top = baseTop + bars.top)
            binding.scroll.updatePadding(bottom = bars.bottom)
            insets
        }

        binding.toolbar.title = categoryName(category)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || rendering) return@addOnButtonCheckedListener
            val rotate = checkedId == R.id.btnModeRotate
            val current = store.load().category(category)
            if (current.changerEnabled != rotate) {
                store.setChangerEnabled(category, rotate)
                refreshAll()
            }
        }
        binding.btnNextImage.setOnClickListener {
            sendBroadcast(Intent(WallpaperController.ACTION_CHANGE_WALLPAPER).setPackage(packageName))
            binding.root.postDelayed({ refreshPreview() }, 700)
        }
        binding.btnPickSingle.setOnClickListener { pickSingle.launch(arrayOf("image/*")) }
        binding.btnRemoveSingle.setOnClickListener {
            store.clearSingleImage(category)
            val file = ImageRepository.singleFile(this, category)
            ThumbLoader.evict(Uri.fromFile(file))
            file.delete()
            Toast.makeText(this, R.string.single_removed, Toast.LENGTH_SHORT).show()
            refreshAll()
        }
        binding.btnAddImages.setOnClickListener { pickImages.launch(arrayOf("image/*")) }
        binding.btnAddFolder.setOnClickListener { pickFolder.launch(null) }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
    }

    private fun refreshAll() {
        settings = store.load()
        val c = settings.category(category)
        hasResolved = false
        resolvedCount = 0
        rendering = true
        binding.toggleMode.check(if (c.changerEnabled) R.id.btnModeRotate else R.id.btnModeSingle)
        rendering = false
        binding.groupSingle.visibility = if (c.changerEnabled) View.GONE else View.VISIBLE
        binding.groupMulti.visibility = if (c.changerEnabled) View.VISIBLE else View.GONE
        binding.btnNextImage.isEnabled = c.changerEnabled
        binding.btnNextImage.alpha = if (c.changerEnabled) 1f else 0.5f
        binding.tvNextHint.setText(if (c.changerEnabled) R.string.next_hint_rotate else R.string.next_hint_single)
        renderSingle(c)
        renderSources(c)
        renderDisplay(c)
        renderOverlay(c)
        updateSubtitle(c)
        refreshPreview()
    }

    private fun updateSubtitle(c: CategorySettings) {
        binding.toolbar.subtitle = when {
            c.changerEnabled && hasResolved -> getString(R.string.category_subtitle_rotate, resolvedCount)
            c.changerEnabled -> getString(R.string.cat_mode_rotate_empty)
            c.hasSingleImage -> getString(R.string.category_subtitle_single)
            else -> getString(R.string.category_subtitle_empty)
        }
    }

    // ---- single image ---------------------------------------------------

    private fun renderSingle(c: CategorySettings) {
        val file = ImageRepository.singleFile(this, category)
        val exists = c.hasSingleImage && file.exists()
        binding.tvSingleName.text = if (exists) (c.singleName ?: file.name) else getString(R.string.single_empty)
        binding.tvSingleState.text = if (exists) {
            getString(R.string.single_ready, categoryName(category))
        } else {
            getString(R.string.single_empty_hint, categoryName(category))
        }
        binding.btnPickSingle.setText(if (exists) R.string.single_replace else R.string.single_pick)
        binding.btnRemoveSingle.visibility = if (exists) View.VISIBLE else View.GONE
        if (exists) {
            ThumbLoader.load(binding.ivSingleThumb, Uri.fromFile(file), 220)
        } else {
            binding.ivSingleThumb.tag = null
            binding.ivSingleThumb.setImageDrawable(null)
        }
    }

    private fun importSingle(uri: Uri) {
        lifecycleScope.launch {
            try {
                val imported = ImageRepository.importSingleImage(this@CategoryActivity, category, uri)
                store.setSingleImage(category, uri.toString(), imported.name, imported.orientation)
                ThumbLoader.evict(Uri.fromFile(ImageRepository.singleFile(this@CategoryActivity, category)))
                refreshAll()
            } catch (_: Throwable) {
                Toast.makeText(this@CategoryActivity, R.string.single_import_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---- rotating sources -----------------------------------------------

    private fun renderSources(c: CategorySettings) {
        val container = binding.containerSources
        container.removeAllViews()
        val sources = c.multiSources
        sourcesJob?.cancel()
        if (sources.isEmpty()) {
            binding.tvRotateSummary.text = getString(R.string.rotate_empty)
            binding.tvRotateEmpty.setText(R.string.rotate_empty_hint)
            binding.tvRotateEmpty.visibility = View.VISIBLE
            updateSubtitle(c)
            return
        }
        binding.tvRotateSummary.text = getString(R.string.cat_mode_rotate_empty)
        binding.tvRotateEmpty.setText(R.string.rotate_empty_hint)
        binding.tvRotateEmpty.visibility = View.GONE
        for (ref in sources) {
            val row = ItemSourceRowBinding.inflate(layoutInflater, container, false)
            val name = sourceName(ref)
            row.tvSourceName.text = name
            if (ref.type == SourceType.TREE) {
                row.tvSourceType.setText(R.string.source_type_folder)
                row.ivSourceIcon.setImageResource(R.drawable.ic_folder)
                row.ivSourceIcon.visibility = View.VISIBLE
                row.ivSourceThumb.tag = null
                row.ivSourceThumb.setImageDrawable(null)
            } else {
                row.tvSourceType.setText(R.string.source_type_image)
                row.ivSourceIcon.visibility = View.GONE
                ThumbLoader.load(row.ivSourceThumb, Uri.parse(ref.uri), 180)
            }
            row.btnRemoveSource.setOnClickListener { confirmRemoveSource(ref, name) }
            container.addView(row.root)
        }
        val s = settings
        sourcesJob = lifecycleScope.launch {
            val list = ImageRepository.resolve(this@CategoryActivity, category, c, s.includeSubDirectories)
            resolvedCount = list.size
            hasResolved = true
            binding.tvRotateSummary.text = getString(R.string.rotate_summary, list.size, sources.size)
            if (list.isEmpty()) {
                binding.tvRotateEmpty.setText(R.string.err_no_files_detail)
                binding.tvRotateEmpty.visibility = View.VISIBLE
            }
            updateSubtitle(store.load().category(category))
            refreshPreview()
        }
    }

    private fun sourceName(ref: ImageSourceRef): String {
        val uri = Uri.parse(ref.uri)
        return if (ref.type == SourceType.TREE) {
            try {
                val id = android.provider.DocumentsContract.getTreeDocumentId(uri)
                val name = id.substringAfter(':', id)
                name.ifEmpty { uri.lastPathSegment ?: id }
            } catch (_: Throwable) {
                uri.lastPathSegment ?: ref.uri
            }
        } else {
            ImageRepository.displayName(this, uri)
        }
    }

    private fun addImageSources(uris: List<Uri>) {
        val current = store.load().category(category)
        val list = current.multiSources.toMutableList()
        var added = 0
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) {
            }
            val ref = ImageSourceRef(SourceType.IMAGE, uri.toString())
            if (!list.contains(ref)) {
                list.add(ref)
                added++
            }
        }
        if (added > 0) {
            store.setMultiSources(category, list)
            ImageRepository.invalidateCache(this, category)
            refreshAll()
        }
    }

    private fun addFolderSource(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
        }
        val current = store.load().category(category)
        val list = current.multiSources.toMutableList()
        val ref = ImageSourceRef(SourceType.TREE, uri.toString())
        if (!list.contains(ref)) {
            list.add(ref)
            store.setMultiSources(category, list)
            ImageRepository.invalidateCache(this, category)
            refreshAll()
        }
    }

    private fun confirmRemoveSource(ref: ImageSourceRef, name: String) {
        Dialogs.showConfirm(
            this,
            getString(R.string.remove_source_title),
            getString(R.string.remove_source_message, name),
            getString(R.string.remove)
        ) {
            val current = store.load().category(category)
            store.setMultiSources(category, current.multiSources - ref)
            ImageRepository.invalidateCache(this, category)
            Toast.makeText(this, R.string.source_removed, Toast.LENGTH_SHORT).show()
            refreshAll()
        }
    }

    // ---- display / overlay ----------------------------------------------

    private fun renderDisplay(c: CategorySettings) {
        val container = binding.containerDisplay
        SettingRows.clear(container)
        SettingRows.addNav(container, getString(R.string.setting_resize_method), value = resizeLabel(c.resizeMethod)) {
            Dialogs.showChoice(
                this, getString(R.string.setting_resize_method),
                ResizeMethod.entries.map { ChoiceItem(resizeLabel(it), resizeDesc(it)) },
                c.resizeMethod.ordinal
            ) { index ->
                store.setResizeMethod(category, ResizeMethod.entries[index])
                refreshAll()
            }
        }
        SettingRows.addSwitch(
            container, getString(R.string.setting_fix_image), getString(R.string.setting_fix_image_summary), c.imageFixed
        ) { checked -> store.setImageFixed(category, checked) }
        SettingRows.divider(container)
        SettingRows.addNav(
            container,
            getString(R.string.setting_border_color),
            summary = getString(R.string.setting_border_color_summary),
            value = hexColor(c.borderColor),
            colorDot = (c.borderColor or 0xFF000000.toInt())
        ) {
            ColorPickerSheet.show(this, getString(R.string.setting_border_color), c.borderColor, allowAlpha = false) { color ->
                store.setBorderColor(category, color)
                refreshAll()
            }
        }
    }

    private fun renderOverlay(c: CategorySettings) {
        val container = binding.containerOverlay
        SettingRows.clear(container)
        SettingRows.addSwitch(
            container, getString(R.string.setting_overlay_enabled), getString(R.string.setting_overlay_enabled_summary), c.overlayEnabled
        ) { checked ->
            store.setOverlayEnabled(category, checked)
            container.post { renderOverlay(store.load().category(category)) }
        }
        if (!c.overlayEnabled) return
        SettingRows.addNav(
            container,
            getString(R.string.setting_overlay_color),
            value = hexColor(c.overlayColor),
            colorDot = c.overlayColor
        ) {
            ColorPickerSheet.show(this, getString(R.string.setting_overlay_color), c.overlayColor, allowAlpha = true) { color ->
                store.setOverlayColor(category, color)
                refreshAll()
            }
        }
        val alphaPercent = ((c.overlayColor ushr 24) and 0xFF) * 100 / 255
        SettingRows.addSlider(container, getString(R.string.setting_overlay_alpha), alphaPercent) { percent ->
            val alpha = (percent * 255 / 100).coerceIn(0, 255)
            val cur = store.load().category(category)
            store.setOverlayColor(category, (alpha shl 24) or (cur.overlayColor and 0xFFFFFF))
        }
    }

    // ---- preview --------------------------------------------------------

    private fun refreshPreview() {
        val c = store.load().category(category)
        val gen = ++previewGen
        previewJob?.cancel()
        binding.ivPreview.setImageDrawable(null)
        binding.ivPreviewPlaceholder.visibility = View.VISIBLE
        binding.tvPreviewTitle.text = getString(R.string.preview_current)
        binding.tvPreviewSubtitle.text = categoryName(category)
        val s = settings
        previewJob = lifecycleScope.launch {
            var uri: Uri? = null
            var label: String? = null
            if (c.changerEnabled) {
                val list = ImageRepository.resolve(this@CategoryActivity, category, c, s.includeSubDirectories)
                val st = stateStore.read(category)
                val item = list.getOrNull(st.imageIndex) ?: list.firstOrNull()
                if (item != null) {
                    uri = Uri.parse(item.uri)
                    label = item.name
                }
            } else if (c.hasSingleImage) {
                val file = ImageRepository.singleFile(this@CategoryActivity, category)
                if (file.exists()) {
                    uri = Uri.fromFile(file)
                    label = c.singleName ?: file.name
                }
            }
            if (gen != previewGen) return@launch
            if (uri == null) {
                binding.tvPreviewTitle.setText(if (c.changerEnabled) R.string.preview_hint_rotate else R.string.preview_hint_single)
                binding.tvPreviewSubtitle.text = categoryName(category)
                return@launch
            }
            val bmp = ThumbLoader.loadBitmap(this@CategoryActivity, uri, 1000)
            if (gen != previewGen) return@launch
            if (bmp != null) {
                binding.ivPreview.setImageBitmap(bmp)
                binding.ivPreviewPlaceholder.visibility = View.GONE
                binding.tvPreviewTitle.text = if (c.changerEnabled) {
                    getString(R.string.preview_latest, label ?: "")
                } else {
                    label ?: getString(R.string.preview_current)
                }
                binding.tvPreviewSubtitle.text = categoryName(category)
            } else {
                binding.tvPreviewTitle.setText(if (c.changerEnabled) R.string.preview_hint_rotate else R.string.preview_hint_single)
                binding.tvPreviewSubtitle.text = categoryName(category)
            }
        }
    }

    companion object {
        private const val EXTRA_CATEGORY = "category"

        fun intent(context: Context, category: SettingsCategory): Intent =
            Intent(context, CategoryActivity::class.java).putExtra(EXTRA_CATEGORY, category.name)
    }
}
