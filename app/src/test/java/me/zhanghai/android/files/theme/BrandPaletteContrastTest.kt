/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.theme

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The brand palette has to keep WCAG AA contrast (4.5:1) for text and icons on the colours they
 * are drawn on, in the light and in the dark theme.
 */
class BrandPaletteContrastTest {
    private val resDir = File("src/main/res")

    private val pairs = listOf(
        "on_primary" to "primary",
        "on_primary_container" to "primary_container",
        "on_secondary" to "secondary",
        "on_secondary_container" to "secondary_container",
        "on_tertiary" to "tertiary",
        "on_tertiary_container" to "tertiary_container",
        "on_error" to "error",
        "on_error_container" to "error_container",
        "on_surface" to "surface",
        "on_surface" to "surface_container_highest",
        "on_surface_variant" to "surface_variant",
        "on_surface_variant" to "surface",
        "on_surface_inverse" to "surface_inverse",
        "primary_inverse" to "surface_inverse",
        "primary" to "surface",
        "primary" to "surface_container_highest"
    )

    @Test
    fun lightPaletteMeetsAaContrast() = checkTheme("light")

    @Test
    fun darkPaletteMeetsAaContrast() = checkTheme("dark")

    @Test
    fun defaultThemeColorsUseTheBrandPalette() {
        val colors = readColors(File(resDir, "values/colors.xml"))
        assertTrue(colors["color_primary_light"] == "@color/brand_primary_light")
        assertTrue(colors["color_primary_dark"] == "@color/brand_primary_dark")
        assertTrue(colors["color_surface_light"] == "@color/brand_surface_light")
        assertTrue(colors["color_surface_dark"] == "@color/brand_surface_dark")
    }

    private fun checkTheme(theme: String) {
        // Both the light and the dark values are declared in the base values folder.
        val colors = readColors(File(resDir, "values/colors_brand.xml"))
        for ((foreground, background) in pairs) {
            val fg = resolve(colors, "brand_" + foreground + "_" + theme)
            val bg = resolve(colors, "brand_" + background + "_" + theme)
            val ratio = contrast(fg, bg)
            assertTrue(
                theme + ": " + foreground + " on " + background + " is %.2f:1, below 4.5:1".format(ratio),
                ratio >= 4.5
            )
        }
    }

    private fun resolve(colors: Map<String, String>, name: String): String {
        val value = colors[name] ?: error("Missing colour " + name)
        return if (value.startsWith("@color/")) resolve(colors, value.removePrefix("@color/")) else value
    }

    private fun readColors(file: File): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("color")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent.trim() }
    }

    private fun contrast(a: String, b: String): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(color: String): Double {
        val value = color.removePrefix("#")
        require(value.length == 6) { "Unexpected colour " + color }
        val channels = (0 until 3).map { value.substring(it * 2, it * 2 + 2).toInt(16) / 255.0 }
            .map { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]
    }
}
