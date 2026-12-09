package com.adrian.basculagarmin.ble

import com.adrian.basculagarmin.data.Measurement
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Junta el peso (2A9D) y la composición (2A9C) de una misma pesada.
 * La báscula manda primero uno y luego el otro, con la misma hora.
 */
class StandardMerger(
    private val myIndex: () -> Int?,
    private val heightCm: Int,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val emit: (Measurement) -> Unit,
) {
    private var weightPart: StandardProtocol.Part? = null
    private var bodyPart: StandardProtocol.Part? = null

    private fun mine(p: StandardProtocol.Part): Boolean {
        val me = myIndex()
        return p.user == null || me == null || p.user == me || p.user == 0xFF
    }
    private fun near(a: Long?, b: Long?) = a == null || b == null || abs(a - b) <= 10

    fun onWeight(p: StandardProtocol.Part) {
        if (!mine(p)) return
        if (weightPart != null) flush()
        if (bodyPart != null && !near(bodyPart!!.ts, p.ts)) flush()
        weightPart = p
        if (bodyPart != null) flush()
    }

    fun onBody(p: StandardProtocol.Part) {
        if (!mine(p)) return
        if (bodyPart != null) flush()
        if (weightPart != null && !near(weightPart!!.ts, p.ts)) flush()
        bodyPart = p
        if (weightPart != null || p.weight != null) flush()
    }

    /** Emite lo pendiente (por ejemplo, un peso sin composición al desconectar). */
    fun flush() {
        val w = weightPart; val b = bodyPart
        weightPart = null; bodyPart = null
        val weight = w?.weight ?: b?.weight ?: return
        if (weight < 10) return
        val ts = w?.ts ?: b?.ts ?: now()
        val fat = b?.fat?.takeIf { it > 0 } ?: 0.0
        val water = b?.waterKg?.let { it / weight * 100 } ?: 0.0
        val musclePct = b?.musclePct?.takeIf { it > 0 } ?: b?.muscleKg?.let { it / weight * 100 } ?: 0.0
        val bone = if (fat > 0 && (b?.softLean ?: 0.0) > 0) (weight - weight * fat / 100 - b!!.softLean!!).coerceIn(0.0, 10.0) else 0.0
        val bmi = w?.bmi ?: if (heightCm in 100..230) weight / ((heightCm / 100.0) * (heightCm / 100.0)) else 0.0
        emit(
            Measurement(
                ts = ts, weight = r2(weight), impedance = (b?.impedance ?: 0.0).roundToInt(),
                fat = r1(fat), water = r1(water), musclePct = r1(musclePct), bone = r2(bone),
                bmr = b?.bmrKcal ?: 0, amr = 0, bmi = r1(bmi),
            )
        )
    }

    private fun r1(x: Double) = (x * 10).roundToInt() / 10.0
    private fun r2(x: Double) = (x * 100).roundToInt() / 100.0
}
