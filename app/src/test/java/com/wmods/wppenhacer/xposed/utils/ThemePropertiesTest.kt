package com.wmods.wppenhacer.xposed.utils

import org.junit.Assert.*
import org.junit.Test
import android.content.SharedPreferences
import java.lang.reflect.Proxy

class ThemePropertiesTest {
    @Test fun editorGlobalsOverrideThemeAndPreserveOtherSettings() {
        val properties = ThemeProperties.parse(
            "/* bubble_colors = true\nbubble_left = #112233\nbubble_right = #445566 */",
            "/* bubble_right = color_system_accent1_700 */"
        )
        assertEquals("true", properties.getProperty("bubble_colors"))
        assertEquals("#112233", properties.getProperty("bubble_left"))
        assertEquals("color_system_accent1_700", properties.getProperty("bubble_right"))
    }

    @Test fun preferencesCallSiteGivesEditorPriorityAndHonorsFeatureGate() {
        val values = mapOf(
            "css_theme" to "/* bubble_left = #112233\nbubble_right = #445566 */",
            "custom_css" to "/* bubble_right = #aabbcc */"
        )
        fun preferences(enabled: Boolean) = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString" -> values[args!![0]] ?: args[1]
                "getBoolean" -> enabled
                else -> error("Unexpected preference access: ${method.name}")
            }
        } as SharedPreferences
        val result = Utils.getProperties(preferences(true), "custom_css", "custom_filters")
        assertEquals("#aabbcc", result.getProperty("bubble_right"))
        assertEquals("#112233", result.getProperty("bubble_left"))
        assertTrue(Utils.getProperties(preferences(false), "custom_css", "custom_filters").isEmpty())
    }

    @Test fun malformedAndBlankLinesDoNotDiscardValidGlobals() {
        val properties = ThemeProperties.parse("""
            /*
            Theme description

            missing_value =
            = missing_key
            author = "A Theme"
            wallpaper_file = "wall=paper.png"
            bubble_colors = true
            */
            #view { color: red; }
        """.trimIndent())
        assertEquals(3, properties.size)
        assertEquals("A Theme", properties.getProperty("author"))
        assertEquals("wall=paper.png", properties.getProperty("wallpaper_file"))
        assertEquals("true", properties.getProperty("bubble_colors"))
    }

    @Test fun ordinaryCssAndLaterCommentsAreNotGlobals() {
        assertTrue(ThemeProperties.parse("#view {}\n/* bubble_colors = true */").isEmpty())
        assertTrue(ThemeProperties.parse("", "/* unterminated").isEmpty())
    }
}
