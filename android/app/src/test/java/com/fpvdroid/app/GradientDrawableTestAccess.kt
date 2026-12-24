package com.fpvdroid.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable

/**
 * Android's public GradientDrawable API has setters for stroke properties but no getters on every compile SDK.
 * These test-only accessors inspect the platform fields so the UI test can assert the outline it configured.
 */
internal fun GradientDrawable.getStrokeColor(): ColorStateList? {
    val field = GradientDrawable::class.java.getDeclaredField("mStrokeColors")
    field.isAccessible = true
    return field.get(this) as? ColorStateList
}

internal fun GradientDrawable.getStrokeWidth(): Int {
    val field = GradientDrawable::class.java.getDeclaredField("mStrokeWidth")
    field.isAccessible = true
    return field.getInt(this)
}
