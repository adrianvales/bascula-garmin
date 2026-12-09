package com.adrian.basculagarmin.garmin

import com.adrian.basculagarmin.data.Measurement
import java.io.ByteArrayOutputStream
import kotlin.math.roundToLong

/**
 * Archivo FIT de báscula (file type 9, mensaje weight_scale 30).
 * Port de garminconnect/fit.py (FitEncoderWeight): sale idéntico byte a byte.
 */
object FitWeight {
    private const val FIT_EPOCH = 631065600L

    private class F(val num: Int, val size: Int, val type: Int, val value: Double?, val scale: Int = 1)

    private val INVALID = mapOf(0x00 to 0xFFL, 0x02 to 0xFFL, 0x84 to 0xFFFFL, 0x86 to 0xFFFFFFFFL, 0x8C to 0L)

    fun crc(bytes: ByteArray): Int {
        val t = intArrayOf(
            0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
            0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
        )
        var crc = 0
        for (bb in bytes) {
            val b = bb.toInt() and 0xFF
            var tmp = t[crc and 0xF]; crc = (crc shr 4) and 0x0FFF; crc = crc xor tmp xor t[b and 0xF]
            tmp = t[crc and 0xF]; crc = (crc shr 4) and 0x0FFF; crc = crc xor tmp xor t[(b shr 4) and 0xF]
        }
        return crc
    }

    fun encode(m: Measurement, nowUnix: Long = System.currentTimeMillis() / 1000): ByteArray {
        val out = ByteArrayOutputStream()
        fun put(v: Long, size: Int) { for (i in 0 until size) out.write(((v ushr (8 * i)) and 0xFF).toInt()) }
        fun msg(lmsg: Int, global: Int, fields: List<F>) {
            out.write(0x40 or lmsg); out.write(0); out.write(0); put(global.toLong(), 2); out.write(fields.size)
            for (f in fields) { out.write(f.num); out.write(f.size); out.write(f.type) }
            out.write(lmsg)
            for (f in fields) {
                val v = f.value
                put(if (v == null) INVALID.getValue(f.type) else (v * f.scale).roundToLong(), f.size)
            }
        }
        fun opt(x: Double): Double? = if (x > 0) x else null

        val ts = (m.ts - FIT_EPOCH).toDouble()
        msg(0, 0, listOf(F(3, 4, 0x8C, null), F(4, 4, 0x86, (nowUnix - FIT_EPOCH).toDouble()), F(1, 2, 0x84, null),
            F(2, 2, 0x84, null), F(5, 2, 0x84, null), F(0, 1, 0x00, 9.0)))
        msg(1, 49, listOf(F(0, 2, 0x84, null), F(1, 1, 0x02, null)))
        msg(2, 23, listOf(F(253, 4, 0x86, ts), F(3, 4, 0x8C, null), F(7, 4, 0x86, null), F(8, 4, 0x86, null),
            F(2, 2, 0x84, null), F(4, 2, 0x84, null), F(5, 2, 0x84, null), F(10, 2, 0x84, null),
            F(0, 1, 0x02, null), F(1, 1, 0x02, null), F(6, 1, 0x02, null), F(11, 1, 0x02, null)))
        msg(3, 30, listOf(
            F(253, 4, 0x86, ts),
            F(0, 2, 0x84, m.weight, 100),
            F(1, 2, 0x84, opt(m.fat), 100),
            F(2, 2, 0x84, opt(m.water), 100),
            F(3, 2, 0x84, null, 100),
            F(4, 2, 0x84, opt(m.bone), 100),
            F(5, 2, 0x84, opt(m.muscleKg), 100),
            F(7, 2, 0x84, opt(m.bmr.toDouble()), 4),
            F(9, 2, 0x84, opt(m.amr.toDouble()), 4),
            F(8, 1, 0x02, null), F(10, 1, 0x02, null), F(11, 1, 0x02, null),
            F(13, 2, 0x84, opt(m.bmi), 10),
        ))

        val data = out.toByteArray()
        val header = ByteArrayOutputStream().apply {
            write(12); write(16); write(108); write(0)
            val n = data.size.toLong()
            for (i in 0 until 4) write(((n ushr (8 * i)) and 0xFF).toInt())
            write(".FIT".toByteArray(Charsets.US_ASCII))
        }.toByteArray()
        val all = header + data
        val c = crc(all)
        return all + byteArrayOf((c and 0xFF).toByte(), ((c shr 8) and 0xFF).toByte())
    }
}
