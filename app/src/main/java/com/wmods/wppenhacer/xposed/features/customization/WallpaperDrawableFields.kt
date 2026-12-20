package com.wmods.wppenhacer.xposed.features.customization

import java.lang.reflect.Field
import java.lang.reflect.Modifier

internal object WallpaperDrawableFields {
    fun ofType(type: Class<*>, fieldType: Class<*>): List<Field> =
        generateSequence(type) { it.superclass }
            .takeWhile { it.name != "android.graphics.drawable.Drawable" }
            .flatMap { it.declaredFields.asSequence() }
            .filter { it.type == fieldType && !Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
            .toList()

    fun backdrop(instance: Any, fields: List<Field>): Field? =
        fields.singleOrNull { (it.getInt(instance) ushr 24) == 255 }
}
