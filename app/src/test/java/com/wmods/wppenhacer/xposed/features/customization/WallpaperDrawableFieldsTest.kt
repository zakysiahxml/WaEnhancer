package com.wmods.wppenhacer.xposed.features.customization

import org.junit.Assert.*
import org.junit.Test

class WallpaperDrawableFieldsTest {
    private open class Parent {
        private val paint = "pattern paint"
    }

    private class Wallpaper : Parent() {
        private val backdrop = 0xff101820.toInt()
        private val width = 400
        companion object { private const val STATIC_COLOR = -1 }
    }

    private class Ambiguous {
        private val background = 0xff101820.toInt()
        private val foreground = 0xffe0e0e0.toInt()
    }

    @Test fun privateInheritedFieldsAreAccessible() {
        val fields = WallpaperDrawableFields.ofType(Wallpaper::class.java, String::class.java)
        assertEquals("pattern paint", fields.single().get(Wallpaper()))
    }

    @Test fun extraIntegersAndStaticColorsDoNotBreakBackdropSelection() {
        val wallpaper = Wallpaper()
        val fields = WallpaperDrawableFields.ofType(Wallpaper::class.java, Int::class.javaPrimitiveType!!)
        val backdrop = WallpaperDrawableFields.backdrop(wallpaper, fields)
        assertNotNull(backdrop)
        backdrop!!.setInt(wallpaper, 0xff223344.toInt())
        assertEquals(0xff223344.toInt(), backdrop.getInt(wallpaper))
        assertEquals(400, fields.single { it.name == "width" }.getInt(wallpaper))
    }

    @Test fun ambiguousBackdropIsLeftUntouched() {
        val fields = WallpaperDrawableFields.ofType(Ambiguous::class.java, Int::class.javaPrimitiveType!!)
        assertNull(WallpaperDrawableFields.backdrop(Ambiguous(), fields))
    }
}
