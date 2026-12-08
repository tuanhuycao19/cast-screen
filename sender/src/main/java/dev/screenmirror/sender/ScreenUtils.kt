package dev.screenmirror.sender

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display

/** Kích thước thật của màn hình chính (theo hướng xoay hiện tại). */
fun Context.realScreenMetrics(): DisplayMetrics {
    val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION")
    display.getRealMetrics(metrics)
    return metrics
}
