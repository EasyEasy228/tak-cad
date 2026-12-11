package com.takdispatch.core.logic

import kotlin.math.ceil

object EtaCalculator {
    const val DEFAULT_PATROL_SPEED_MPS = 11.11 // ~40 km/h
    const val MIN_VALID_SPEED_MPS = 1.0

    fun estimateSeconds(distanceMeters: Double, currentSpeedMps: Double? = null): Long {
        if (distanceMeters <= 0.0) return 0L
        val speed = if (currentSpeedMps != null && currentSpeedMps >= MIN_VALID_SPEED_MPS) {
            currentSpeedMps
        } else {
            DEFAULT_PATROL_SPEED_MPS
        }
        return (distanceMeters / speed).toLong()
    }

    fun formatEta(seconds: Long, russian: Boolean = true): String {
        if (seconds < 60L) return if (russian) "<1 мин" else "<1 min"
        val mins = ceil(seconds / 60.0).toLong()
        return if (mins >= 60L) {
            val h = mins / 60L
            val m = mins % 60L
            if (russian) "~${h}ч ${m}м" else "~${h}h ${m}m"
        } else {
            if (russian) "~$mins мин" else "~$mins min"
        }
    }
}
