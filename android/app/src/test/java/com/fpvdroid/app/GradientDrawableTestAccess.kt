package com.fpvdroid.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import java.lang.reflect.Field

/**
 * GradientDrawable exposes stroke setters but no getters in the compile SDK used by this project.
 * Android and Robolectric keep the stroke values in the drawable's constant state, and their
 * internal field names differ. Inspect the state by type/name rather than assuming a framework
 * implementation detail on GradientDrawable itself.
 */
private fun GradientDrawable.strokeStateField(predicate: (Field) -> Boolean): Any? {
    val state = constantState ?: return null
    var type: Class<*>? = state.javaClass
    while (type != null) {
        for (field in type.declaredFields) {
            if (!predicate(field)) continue
            try {
                field.isAccessible = true
                return field.get(state)
            } catch (_: ReflectiveOperationException) {
                // Try another matching field in this implementation.
            } catch (_: RuntimeException) {
                // Some platform implementations restrict reflective access.
            }
        }
        type = type.superclass
    }
    return null
}

internal fun GradientDrawable.getStrokeColor(): ColorStateList? =
    strokeStateField { it.name.contains("stroke", ignoreCase = true) &&
        ColorStateList::class.java.isAssignableFrom(it.type) } as? ColorStateList

internal fun GradientDrawable.getStrokeWidth(): Int =
    (strokeStateField { it.name.contains("stroke", ignoreCase = true) &&
        (it.type == Int::class.javaPrimitiveType || Number::class.java.isAssignableFrom(it.type)) } as? Number)
        ?.toInt() ?: 0
