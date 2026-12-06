package com.senk.gallery.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [GallerySettings] 的纯逻辑单测：只覆盖「读取值校验」部分，不依赖 Android Context。
 * SharedPreferences 读写与 AppCompatDelegate 生效属于界面/设备行为，走真机手测。
 */
class GallerySettingsTest {

    @Test
    fun gridColumns_invalidValuesFallBackToDefault() {
        assertEquals(4, GallerySettings.normalizeColumns(0))
        assertEquals(4, GallerySettings.normalizeColumns(-1))
        assertEquals(4, GallerySettings.normalizeColumns(2))
        assertEquals(4, GallerySettings.normalizeColumns(6))
        assertEquals(4, GallerySettings.normalizeColumns(99))
    }

    @Test
    fun gridColumns_supportedValuesAreKept() {
        for (columns in GallerySettings.SUPPORTED_COLUMNS) {
            assertEquals(columns, GallerySettings.normalizeColumns(columns))
        }
    }

    @Test
    fun themeMode_supportedValuesAreParsed() {
        assertEquals(GallerySettings.ThemeMode.LIGHT, GallerySettings.parseThemeMode("light"))
        assertEquals(GallerySettings.ThemeMode.DARK, GallerySettings.parseThemeMode("dark"))
        assertEquals(GallerySettings.ThemeMode.SYSTEM, GallerySettings.parseThemeMode("system"))
    }

    @Test
    fun themeMode_nullFallsBackToSystem() {
        assertEquals(GallerySettings.ThemeMode.SYSTEM, GallerySettings.parseThemeMode(null))
    }

    @Test
    fun themeMode_unknownValueFallsBackToSystem() {
        assertEquals(GallerySettings.ThemeMode.SYSTEM, GallerySettings.parseThemeMode(""))
        assertEquals(GallerySettings.ThemeMode.SYSTEM, GallerySettings.parseThemeMode("unknown"))
        assertEquals(GallerySettings.ThemeMode.SYSTEM, GallerySettings.parseThemeMode("DARK"))
    }

    @Test
    fun shouldRunSmartClassify_requiresEnabledAndPermission() {
        assertTrue(GallerySettings.shouldRunSmartClassify(enabled = true, hasMediaPermission = true))
        assertFalse(GallerySettings.shouldRunSmartClassify(enabled = true, hasMediaPermission = false))
        assertFalse(GallerySettings.shouldRunSmartClassify(enabled = false, hasMediaPermission = true))
        assertFalse(GallerySettings.shouldRunSmartClassify(enabled = false, hasMediaPermission = false))
    }
}
