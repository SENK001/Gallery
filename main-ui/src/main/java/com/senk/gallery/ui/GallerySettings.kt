package com.senk.gallery.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate

/**
 * 应用级可配置项：主题模式、宫格列数与智能分类开关。
 *
 * 为什么放在 `main-ui`：主题要影响所有页面，宫格列数由 `main-ui` 的
 * `PhotosFragment` / `AlbumDetailActivity` / `RecentlyDeletedActivity` /
 * `ImagePickerActivity` 读取；智能分类门控同时被 `main-ui` 的 `AlbumsFragment`
 * 与主模块的 `MainActivity` 使用。主模块的 `SettingsActivity` 与 `GalleryApp`
 * 通过 `api project(':main-ui')` 直接调用本对象。
 *
 * 存储：SharedPreferences 文件 `gallery_settings`（应用私有）。
 * - `theme_mode`：`system` / `light` / `dark`，缺省 / 非法值按 `system` 处理；
 * - `grid_columns`：3 / 4 / 5，缺省 / 非法值按 4 处理；
 * - `smart_classify_enabled`：缺省为 true（保留引入该功能时的默认行为）。
 *
 * 旧版本没有这个文件，读取时的默认值正好等于改动前的行为（跟随系统、4 列；
 * 智能分类对没有开关的旧版本保持开启），因此不需要数据迁移。
 */
object GallerySettings {

    /** 主题模式：跟随系统 / 强制浅色 / 强制深色。 */
    enum class ThemeMode { SYSTEM, LIGHT, DARK }

    /** 宫格默认列数（与改动前 `PhotosFragment` 等页面的硬编码值一致）。 */
    const val DEFAULT_COLUMNS = 4

    /** 设置页提供的合法列数。 */
    val SUPPORTED_COLUMNS = listOf(3, 4, 5)

    /** 智能分类开关默认值（与引入该功能时的行为一致）。 */
    const val DEFAULT_SMART_CLASSIFY_ENABLED = true

    private const val FILE = "gallery_settings"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_GRID_COLUMNS = "grid_columns"
    private const val KEY_SMART_CLASSIFY = "smart_classify_enabled"

    private const val THEME_SYSTEM = "system"
    private const val THEME_LIGHT = "light"
    private const val THEME_DARK = "dark"

    /** 当前主题模式；缺失或未知字符串回退「跟随系统」。 */
    fun themeMode(context: Context): ThemeMode =
        parseThemeMode(prefs(context).getString(KEY_THEME_MODE, null))

    fun setThemeMode(context: Context, mode: ThemeMode) {
        prefs(context).edit().putString(KEY_THEME_MODE, themeValue(mode)).apply()
    }

    /** 当前宫格列数；缺失或非法值回退 [DEFAULT_COLUMNS]。 */
    fun gridColumns(context: Context): Int =
        normalizeColumns(prefs(context).getInt(KEY_GRID_COLUMNS, DEFAULT_COLUMNS))

    fun setGridColumns(context: Context, columns: Int) {
        prefs(context).edit()
            .putInt(KEY_GRID_COLUMNS, normalizeColumns(columns))
            .apply()
    }

    /** 智能分类是否开启；缺失时按 [DEFAULT_SMART_CLASSIFY_ENABLED]。 */
    fun isSmartClassifyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SMART_CLASSIFY, DEFAULT_SMART_CLASSIFY_ENABLED)

    fun setSmartClassifyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SMART_CLASSIFY, enabled).apply()
    }

    /**
     * 智能分类是否需要运行：**用户开关打开**且**已授予媒体权限**。
     *
     * `MainActivity` 的 `onStart` / 权限授予回调都走这里，避免两处各自拼条件导致
     * 「关掉开关后仍启动扫描」这类不一致。
     */
    fun shouldRunSmartClassify(enabled: Boolean, hasMediaPermission: Boolean): Boolean =
        enabled && hasMediaPermission

    /**
     * 把已保存的主题应用到 AppCompat。
     *
     * 冷启动时由 `GalleryApp.onCreate()` 调用；设置页切换主题后立即再调用一次，
     * `AppCompatDelegate` 会重建当前已启动的 Activity，使 values-night / 明暗色板生效。
     */
    fun applyNightMode(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (themeMode(context)) {
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            },
        )
    }

    internal fun parseThemeMode(raw: String?): ThemeMode = when (raw) {
        THEME_LIGHT -> ThemeMode.LIGHT
        THEME_DARK -> ThemeMode.DARK
        else -> ThemeMode.SYSTEM
    }

    internal fun normalizeColumns(columns: Int): Int =
        if (columns in SUPPORTED_COLUMNS) columns else DEFAULT_COLUMNS

    private fun themeValue(mode: ThemeMode): String = when (mode) {
        ThemeMode.SYSTEM -> THEME_SYSTEM
        ThemeMode.LIGHT -> THEME_LIGHT
        ThemeMode.DARK -> THEME_DARK
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
