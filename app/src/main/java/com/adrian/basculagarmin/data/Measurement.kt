package com.adrian.basculagarmin.data

import kotlin.math.roundToInt

/** Una pesada tal como la entrega la báscula (formato Beurer/Sanitas). */
data class Measurement(
    val ts: Long,              // segundos unix (UTC)
    val weight: Double,        // kg
    val impedance: Int = 0,    // ohm
    val fat: Double = 0.0,     // %
    val water: Double = 0.0,   // %
    val musclePct: Double = 0.0, // %
    val bone: Double = 0.0,    // kg
    val bmr: Int = 0,          // kcal/día
    val amr: Int = 0,          // kcal/día
    val bmi: Double = 0.0,
    val uploaded: Boolean = false,
    val uploadError: String? = null,
) {
    /** Garmin quiere el músculo en kg, la báscula lo da en %. */
    val muscleKg: Double get() = if (musclePct > 0) ((weight * musclePct / 100) * 100).roundToInt() / 100.0 else 0.0
    val hasComposition: Boolean get() = fat > 0

    /** Misma pesada aunque llegue dos veces (memoria de la báscula + en vivo). */
    fun sameAs(o: Measurement) = kotlin.math.abs(ts - o.ts) < 60 && kotlin.math.abs(weight - o.weight) < 0.2
}
