package com.senk.gallery

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch
import com.senk.gallery.ui.GallerySettings
import com.senk.gallery.ui.dialog.GalleryDialog
import com.senk.gallery.ui.theme.ThemeUtils

/**
 * 设置页：显示（主题 / 宫格列数 / 智能分类）+ 隐私（政策 / 权限管理）+ 关于（版本）。
 *
 * 入口是主界面标题栏的「⋯」溢出菜单（照片页 / 相册页普通态可见，多选态隐藏）。
 * 设置读写收敛在 `main-ui` 的 [GallerySettings]：
 * - 主题写入后立即 `applyNightMode`，AppCompat 会重建已启动的 Activity；
 * - 宫格列数由各宫格宿主在创建 / resume 时读取，返回照片页即生效；
 * - 智能分类开关由 `MainActivity` / `AlbumsFragment` 读取，关闭后不启动扫描并隐藏分区。
 *
 * 本页是普通 toolbar + 滚动内容页（不是铺满式宫格页），系统栏 inset 直接作为根布局 padding。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var themeValue: TextView
    private lateinit var gridColumnsValue: TextView
    private lateinit var smartClassifySwitch: MaterialSwitch
    private lateinit var versionValue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_settings)
        ThemeUtils.applySystemBarAppearance(this, ThemeUtils.surfaceChrome(this))

        themeValue = findViewById(R.id.settings_theme_value)
        gridColumnsValue = findViewById(R.id.settings_grid_columns_value)
        smartClassifySwitch = findViewById(R.id.settings_smart_classify_switch)
        versionValue = findViewById(R.id.settings_version_value)

        setupToolbar()
        applyInsets()
        bindRows()
        render()
    }

    override fun onResume() {
        super.onResume()
        // 从系统权限设置返回、或主题切换重建后重新读取一次当前值。
        render()
    }

    private fun setupToolbar() {
        val toolbar = findViewById<MaterialToolbar>(R.id.settings_toolbar)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    }

    /** 本页不是铺满式页面：把 system bars 的 inset 直接作为根布局 padding。 */
    private fun applyInsets() {
        val root = findViewById<View>(R.id.settings_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun bindRows() {
        findViewById<View>(R.id.settings_theme_row).setOnClickListener { showThemeDialog() }
        findViewById<View>(R.id.settings_grid_columns_row).setOnClickListener {
            showGridColumnsDialog()
        }
        // 开关先行读值再挂监听，避免初始化时触发一次无意义的写入。
        smartClassifySwitch.isChecked = GallerySettings.isSmartClassifyEnabled(this)
        smartClassifySwitch.setOnCheckedChangeListener { _, checked ->
            GallerySettings.setSmartClassifyEnabled(this, checked)
        }
        // 整行可点：点标题/说明也能切换，扩大触摸目标（开关自身点击由控件处理）。
        findViewById<View>(R.id.settings_smart_classify_row).setOnClickListener {
            smartClassifySwitch.toggle()
        }
        findViewById<View>(R.id.settings_privacy_policy_row).setOnClickListener {
            PrivacyPolicyDialog.show(this)
        }
        findViewById<View>(R.id.settings_permissions_row).setOnClickListener {
            openAppSettings()
        }
    }

    private fun render() {
        themeValue.text = getString(themeLabel(GallerySettings.themeMode(this)))
        gridColumnsValue.text = getString(
            R.string.settings_grid_columns_value,
            GallerySettings.gridColumns(this),
        )
        val smartEnabled = GallerySettings.isSmartClassifyEnabled(this)
        if (smartClassifySwitch.isChecked != smartEnabled) {
            smartClassifySwitch.isChecked = smartEnabled
        }
        versionValue.text = readVersionName()
    }

    private fun showThemeDialog() {
        val modes = GallerySettings.ThemeMode.entries
        val labels = modes.map { getString(themeLabel(it)) }
        GalleryDialog.builder(this)
            .setTitle(getString(R.string.settings_theme))
            .setItems(labels) { index ->
                val mode = modes[index]
                if (mode == GallerySettings.themeMode(this)) {
                    return@setItems
                }
                GallerySettings.setThemeMode(this, mode)
                // AppCompatDelegate 重建当前 Activity（以及下层 MainActivity），重建后按新主题渲染。
                GallerySettings.applyNightMode(this)
            }
            .show()
    }

    private fun showGridColumnsDialog() {
        val columns = GallerySettings.SUPPORTED_COLUMNS.toList()
        val labels = columns.map { getString(R.string.settings_grid_columns_value, it) }
        GalleryDialog.builder(this)
            .setTitle(getString(R.string.settings_grid_columns))
            .setItems(labels) { index ->
                GallerySettings.setGridColumns(this, columns[index])
                render()
            }
            .show()
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, R.string.settings_open_failed, Toast.LENGTH_SHORT).show()
            }
    }

    private fun readVersionName(): String = runCatching {
        packageManager.getPackageInfo(
            packageName,
            PackageManager.PackageInfoFlags.of(0),
        ).versionName
    }.getOrNull() ?: getString(R.string.settings_version_unknown)

    private fun themeLabel(mode: GallerySettings.ThemeMode): Int = when (mode) {
        GallerySettings.ThemeMode.SYSTEM -> R.string.settings_theme_system
        GallerySettings.ThemeMode.LIGHT -> R.string.settings_theme_light
        GallerySettings.ThemeMode.DARK -> R.string.settings_theme_dark
    }
}
