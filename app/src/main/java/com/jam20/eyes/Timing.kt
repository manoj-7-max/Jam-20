package com.jam20.eyes

internal enum class Threshold { NONE, WARNING, BREAK }

internal fun accumulate(
    used: Long, from: Long, to: Long, screenOn: Boolean, breakPending: Boolean,
): Long = if (screenOn && !breakPending) used + (to - from).coerceAtLeast(0) else used

internal fun threshold(used: Long, warningAt: Long, breakAt: Long, warned: Boolean): Threshold =
    when {
        used >= breakAt -> Threshold.BREAK
        used >= warningAt && !warned -> Threshold.WARNING
        else -> Threshold.NONE
    }

internal fun displayedSeconds(milliseconds: Long): Long =
    (milliseconds.coerceAtLeast(0) + SECOND - 1) / SECOND

internal fun overlap(start: Long, end: Long, rangeStart: Long, rangeEnd: Long): Long =
    (minOf(end, rangeEnd) - maxOf(start, rangeStart)).coerceAtLeast(0)
