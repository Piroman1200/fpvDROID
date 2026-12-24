package com.fpvdroid.app

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable

/**
 * Public GradientDrawable accessors are stable across Android versions; use them instead of depending on
 * framework-private field names, which differ between platform and Robolectric implementations.
 */
internal fun GradientDrawable.getStrokeColor(): ColorStateList? = strokeColor

internal fun GradientDrawable.getStrokeWidth(): Int = strokeWidth
