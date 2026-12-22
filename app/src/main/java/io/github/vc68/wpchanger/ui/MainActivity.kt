package io.github.vc68.wpchanger.ui

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import io.github.vc68.wpchanger.BuildConfig
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.core.Effect
import io.github.vc68.wpchanger.core.EngineStatus
import io.github.vc68.wpchanger.core.ImageRepository
import io.github.vc68.wpchanger.core.Interpolation
import io.github.vc68.wpchanger.core.Order
import io.github.vc68.wpchanger.core.Settings
import io.github.vc68.wpchanger.core.SettingsCategory
import io.github.vc68.wpchanger.core.SettingsStore
import io.github.vc68.wpchanger.core.StateStore
import io.github.vc68.wpchanger.databinding.ActivityMainBinding
import io.github.vc68.wpchanger.wallpaper.WallpaperController
import io.github.vc68.wpchanger.wallpaper.WpChangerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: SettingsStore
    private lateinit var stateStore: StateStore
    private lateinit var adapter: CategoryCardAdapter
    private var settings: Settings = Settings()
    private var refreshJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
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

        val spanCount = if (resources.configuration.smallestScreenWidthDp >= 600) 4 else 2
        adapter = CategoryCardAdapter(
            onClick = { category -> startActivity(CategoryActivity.intent(this, category)) },
            onIndependentChanged = { category, checked ->
                store.setCategoryEnabled(category, checked)
                refreshAll()
            }
        )
        binding.rvCategories.layoutManager = GridLayoutManager(this, spanCount)
        binding.rvCategories.adapter = adapter

        binding.btnSetWallpaper.setOnClickListener { openWallpaperPicker() }
        binding.btnNext.setOnClickListener { requestNextImage() }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
    }

    private fun refreshAll() {
        settings = store.load()
        val active = isLiveWallpaperActive()
        binding.heroTitle.setText(if (active) R.string.status_active_title else R.string.status_inactive_title)
        binding.heroSubtitle.setText(if (active) R.string.status_active_subtitle else R.string.status_inactive_subtitle)
        binding.heroBadge.setText(if (active) R.string.status_live_on else R.string.status_live_off)
        binding.btnSetWallpaper.setText(if (active) R.string.action_open_wallpaper_settings else R.string.action_set_wallpaper)
        binding.tvFooter.text = getString(R.string.footer_credit, BuildConfig.VERSION_NAME)
        renderRotation()
        renderQuality()
        renderOther()
        refreshCards()
    }

    private fun isLiveWallpaperActive(): Boolean {
        val info = WallpaperManager.getInstance(this).wallpaperInfo
        if (info != null) return info.packageName == packageName
        // Some ROMs return null from getWallpaperInfo() even for an active live wallpaper.
        return EngineStatus.isAlive(this)
    }

    private fun openWallpaperPicker() {
        val component = ComponentName(this, WpChangerService::class.java)
        try {
            startActivity(
                Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                    .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
            )
        } catch (_: Throwable) {
            try {
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            } catch (_: Throwable) {
                Toast.makeText(this, R.string.toast_no_wallpaper_chooser, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun requestNextImage() {
        if (!isLiveWallpaperActive()) {
            Toast.makeText(this, R.string.toast_set_wallpaper_first, Toast.LENGTH_SHORT).show()
            return
        }
        val anyRotating = SettingsCategory.entries.any { settings.isCategoryEnabled(it) && settings.category(it).changerEnabled }
        if (!anyRotating) {
            Toast.makeText(this, R.string.toast_next_image_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        sendBroadcast(Intent(WallpaperController.ACTION_CHANGE_WALLPAPER).setPackage(packageName))
        Toast.makeText(this, R.string.toast_next_image_done, Toast.LENGTH_SHORT).show()
    }

    // ---- sections -------------------------------------------------------

    private fun renderRotation() {
        val c = binding.containerRotation
        SettingRows.clear(c)
        val s = settings
        SettingRows.addSwitch(
            c, getString(R.string.setting_trigger_timer), getString(R.string.setting_trigger_timer_summary), s.triggerTimer
        ) { checked ->
            store.setTriggerTimer(checked)
            c.post { settings = store.load(); renderRotation() }
        }
        if (s.triggerTimer) {
            SettingRows.addNav(c, getString(R.string.setting_interval), value = intervalSummary(s.intervalSeconds)) {
                IntervalDialog.show(this, s.intervalSeconds) { seconds ->
                    store.setIntervalSeconds(seconds)
                    settings = store.load()
                    renderRotation()
                }
            }
        }
        SettingRows.divider(c)
        SettingRows.addSwitch(
            c, getString(R.string.setting_trigger_lock), getString(R.string.setting_trigger_lock_summary), s.triggerLock
        ) { store.setTriggerLock(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_trigger_rotation), getString(R.string.setting_trigger_rotation_summary), s.triggerRotation
        ) { store.setTriggerRotation(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_trigger_double_tap), getString(R.string.setting_trigger_double_tap_summary), s.triggerDoubleTap
        ) { store.setTriggerDoubleTap(it); settings = store.load() }
        SettingRows.divider(c)
        SettingRows.addNav(c, getString(R.string.setting_order), value = orderLabel(s.order)) {
            Dialogs.showChoice(
                this, getString(R.string.setting_order),
                Order.entries.map { ChoiceItem(orderLabel(it), orderDesc(it)) },
                s.order.ordinal
            ) { index ->
                store.setOrder(Order.entries[index])
                settings = store.load()
                renderRotation()
            }
        }
        SettingRows.addNav(c, getString(R.string.setting_effect), value = effectLabel(s.effect)) {
            Dialogs.showChoice(
                this, getString(R.string.setting_effect),
                Effect.entries.map { ChoiceItem(effectLabel(it), effectDesc(it)) },
                s.effect.ordinal
            ) { index ->
                store.setEffect(Effect.entries[index])
                settings = store.load()
                renderRotation()
            }
        }
        SettingRows.addSwitch(
            c, getString(R.string.setting_effect_on_unlock), getString(R.string.setting_effect_on_unlock_summary), s.effectOnUnlock
        ) { store.setEffectOnUnlock(it); settings = store.load() }
    }

    private fun renderQuality() {
        val c = binding.containerQuality
        SettingRows.clear(c)
        val s = settings
        SettingRows.addSwitch(
            c, getString(R.string.setting_include_subdirs), getString(R.string.setting_include_subdirs_summary), s.includeSubDirectories
        ) { store.setIncludeSubDirectories(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_low_res), getString(R.string.setting_low_res_summary), s.useLowRes
        ) { store.setUseLowRes(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_16bit), getString(R.string.setting_16bit_summary), s.use16BitColor
        ) { store.setUse16BitColor(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_reduce_texture), getString(R.string.setting_reduce_texture_summary), s.reduceMaxTextureSize
        ) { store.setReduceMaxTextureSize(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_exclude_status_bar), getString(R.string.setting_exclude_status_bar_summary), s.excludeStatusBar
        ) { store.setExcludeStatusBar(it); settings = store.load() }
        SettingRows.addSwitch(
            c, getString(R.string.setting_exclude_nav_bar), getString(R.string.setting_exclude_nav_bar_summary), s.excludeNavBar
        ) { store.setExcludeNavBar(it); settings = store.load() }
        SettingRows.divider(c)
        SettingRows.addNav(c, getString(R.string.setting_interpolation), value = interpolationLabel(s.interpolation)) {
            Dialogs.showChoice(
                this, getString(R.string.setting_interpolation),
                Interpolation.entries.map { ChoiceItem(interpolationLabel(it), interpolationDesc(it)) },
                s.interpolation.ordinal
            ) { index ->
                store.setInterpolation(Interpolation.entries[index])
                settings = store.load()
                renderQuality()
            }
        }
    }

    private fun renderOther() {
        val c = binding.containerOther
        SettingRows.clear(c)
        SettingRows.addNav(c, getString(R.string.other_licenses)) {
            Dialogs.showMessage(this, getString(R.string.licenses_title), getString(R.string.licenses_body))
        }
        SettingRows.addNav(c, getString(R.string.other_about)) {
            Dialogs.showMessage(
                this, getString(R.string.about_title),
                getString(R.string.about_body, BuildConfig.VERSION_NAME)
            )
        }
    }

    // ---- category cards -------------------------------------------------

    private fun refreshCards() {
        refreshJob?.cancel()
        val s = settings
        refreshJob = lifecycleScope.launch {
            val models = withContext(Dispatchers.IO) {
                SettingsCategory.entries.map { cat ->
                    val enabled = s.isCategoryEnabled(cat)
                    var effective = cat
                    if (!enabled) {
                        effective = cat.fallback
                        if (!s.isCategoryEnabled(effective)) effective = SettingsCategory.PORTRAIT
                    }
                    val cs = s.category(effective)
                    var count = 0
                    var previewUri: Uri? = null
                    val rotating = cs.changerEnabled
                    if (rotating) {
                        val list = ImageRepository.resolve(this@MainActivity, effective, cs, s.includeSubDirectories)
                        count = list.size
                        val st = stateStore.read(effective)
                        val uriStr = st.latestImage ?: list.firstOrNull()?.uri
                        previewUri = uriStr?.let { Uri.parse(it) }
                    } else if (cs.hasSingleImage) {
                        val file = ImageRepository.singleFile(this@MainActivity, effective)
                        if (file.exists()) previewUri = Uri.fromFile(file)
                    }
                    val status = when {
                        !enabled -> getString(R.string.cat_follow, categoryName(cat.fallback))
                        rotating -> if (count > 0) getString(R.string.cat_mode_rotate, count) else getString(R.string.cat_mode_rotate_empty)
                        cs.hasSingleImage -> getString(R.string.cat_mode_single)
                        else -> getString(R.string.cat_mode_single_empty)
                    }
                    val badge = when {
                        cat == SettingsCategory.PORTRAIT -> getString(R.string.cat_badge_default)
                        enabled -> getString(R.string.cat_switch_independent)
                        else -> null
                    }
                    CategoryCardModel(
                        category = cat,
                        title = categoryName(cat),
                        status = status,
                        badge = badge,
                        previewUri = previewUri,
                        rotating = rotating,
                        independent = enabled,
                        showSwitch = cat != SettingsCategory.PORTRAIT
                    )
                }
            }
            adapter.submit(models)
        }
    }
}
