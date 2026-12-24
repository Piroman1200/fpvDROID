package com.fpvdroid.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import java.lang.reflect.Field

/**
 * GradientDrawable has stroke setters but no public stroke getters in the compile SDK used here.
 * The values live in its ConstantState; inspect fields by semantic type/name because Android and
 * Robolectric use different implementation classes and field layouts.
 */
private fun GradientDrawable.strokeStateValue(predicate: (Field) -> Boolean): Any? {
    val state = constantState ?: return null
    var type: Class<*>? = state.javaClass
    while (type != null) {
        for (field in type.declaredFields) {
            if (!predicate(field)) continue
            try {
                field.isAccessible = true
                return field.get(state)
            } catch (_: ReflectiveOperationException) {
                // Continue in case another implementation field matches.
            } catch (_: RuntimeException) {
                // Reflection may be restricted by a platform implementation.
            }
        }
        type = type.superclass
    }
    return null
}

internal fun GradientDrawable.getStrokeColor(): ColorStateList? =
    strokeStateValue { field ->
        field.name.contains("stroke", ignoreCase = true) &&
            ColorStateList::class.java.isAssignableFrom(field.type)
    } as? ColorStateList

internal fun GradientDrawable.getStrokeWidth(): Int =
    (strokeStateValue { field ->
        field.name.contains("stroke", ignoreCase = true) &&
            (field.type == Int::class.javaPrimitiveType || Number::class.java.isAssignableFrom(field.type))
    } as? Number)?.toInt() ?: 0
