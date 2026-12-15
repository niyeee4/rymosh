package com.rifevk.nie.shared.util

import kotlin.math.roundToLong

object Fmt {
    fun duration(ms: Long): String {
        if (ms <= 0) return "--:--"
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        fun two(v: Long) = v.toString().padStart(2, '0')
        return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
    }

    fun bytes(value: Long): String {
        if (value <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = value.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) {
            v /= 1024
            i++
        }
        val rounded = (v * 10).roundToLong() / 10.0
        return "$rounded ${units[i]}"
    }

    fun fps(num: Int, den: Int): String {
        if (num <= 0 || den <= 0) return "-- fps"
        return "${fpsNum(num.toDouble() / den)} fps"
    }

    /** Frame rate as a plain number: 24, 23.976, 29.97 ... */
    fun fpsNum(value: Double): String {
        if (value <= 0) return "0"
        val rounded = (value * 1000).roundToLong() / 1000.0
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString()
        else rounded.toString()
    }

    fun resolution(w: Int, h: Int): String = if (w > 0) "$w×$h" else "unknown"
}
