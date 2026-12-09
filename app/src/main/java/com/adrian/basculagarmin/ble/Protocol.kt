package com.adrian.basculagarmin.ble

import com.adrian.basculagarmin.data.Measurement

/**
 * Protocolo Beurer/Sanitas (Sanitas SBF70, Silvercrest SBF75, Crane).
 * Basado en BeurerSanitasHandler de openScale (GPL-3.0).
 *
 * Un único servicio 0xFFE0 / característica 0xFFE1. Cada marco empieza por 0xE7
 * (o 0xE6/0xE9 para INIT/hora), luego el comando y los parámetros.
 */
object Protocol {
    const val START: Int = 0xE7
    fun alt(nibble: Int): Int = 0xE0 or (nibble and 0x0F)

    const val SET_UNIT = 0x4D
    const val STATUS = 0x4F
    const val USER_ADD = 0x31
    const val USER_LIST = 0x33
    const val USER_INFO = 0x34
    const val USER_DETAILS = 0x36
    const val DO_MEAS = 0x40
    const val GET_SAVED = 0x41
    const val SAVED = 0x42
    const val DEL_SAVED = 0x43
    const val WEIGHT = 0x58
    const val MEAS = 0x59
    const val SCALE_ACK = 0xF0
    const val APP_ACK = 0xF1

    fun u8(d: ByteArray, o: Int): Int = d[o].toInt() and 0xFF
    fun be16(d: ByteArray, o: Int): Int = if (o + 1 < d.size) (u8(d, o) shl 8) or u8(d, o + 1) else 0
    fun be32(d: ByteArray, o: Int): Long =
        (u8(d, o).toLong() shl 24) or (u8(d, o + 1).toLong() shl 16) or (u8(d, o + 2).toLong() shl 8) or u8(d, o + 3).toLong()

    fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    fun cmd(command: Int, vararg params: Int): ByteArray = bytes(START, command, *params)

    fun uid(uid: Long): IntArray = IntArray(8) { ((uid ushr (8 * (7 - it))) and 0xFF).toInt() }
    fun uidFrom(d: ByteArray, o: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or u8(d, o + i).toLong()
        return v
    }

    fun ack(incoming: ByteArray): ByteArray = bytes(START, APP_ACK, u8(incoming, 1), u8(incoming, 2), u8(incoming, 3))
    fun needsAck(d: ByteArray): Boolean = d.size >= 4 && u8(d, 0) == START && u8(d, 1) in intArrayOf(USER_INFO, SAVED, MEAS)
    fun isScaleAck(d: ByteArray, forCmd: Int): Boolean = d.size >= 3 && u8(d, 0) == START && u8(d, 1) == SCALE_ACK && u8(d, 2) == forCmd

    fun setTime(unixSeconds: Long): ByteArray = bytes(
        alt(9), ((unixSeconds ushr 24) and 0xFF).toInt(), ((unixSeconds ushr 16) and 0xFF).toInt(),
        ((unixSeconds ushr 8) and 0xFF).toInt(), (unixSeconds and 0xFF).toInt(),
    )

    /** Bloque de medición ya unido (las 2 partes sin cabecera). */
    fun parseMeasurement(b: ByteArray): Measurement {
        val w = be16(b, 4) * 0.05
        return Measurement(
            ts = be32(b, 0) and 0x7FFFFFFF,
            weight = round2(w),
            impedance = be16(b, 6),
            fat = be16(b, 8) / 10.0,
            water = be16(b, 10) / 10.0,
            musclePct = be16(b, 12) / 10.0,
            bone = round2(be16(b, 14) * 0.05),
            bmr = be16(b, 16),
            amr = be16(b, 18),
            bmi = be16(b, 20) / 10.0,
        )
    }

    /** Une marcos 0x42 (pesadas guardadas): impares = 1ª parte, pares = 2ª. */
    fun parseSavedFrames(frames: List<ByteArray>): List<Measurement> {
        val out = mutableListOf<Measurement>()
        var first: ByteArray? = null
        for (d in frames) {
            val part = d.copyOfRange(4, d.size)
            if (u8(d, 3) % 2 == 1) first = part
            else first?.let { out += parseMeasurement(it + part); first = null }
        }
        return out
    }

    /** Une marcos 0x59 (medición en vivo): la parte 1 lleva el usuario, el resto los datos. */
    fun parseLiveFrames(frames: List<ByteArray>): Measurement {
        val data = frames.filter { u8(it, 3) >= 2 }.sortedBy { u8(it, 3) }
            .fold(ByteArray(0)) { acc, d -> acc + d.copyOfRange(4, d.size) }
        return parseMeasurement(data)
    }

    data class RemoteUser(val uid: Long, val name: String, val year: Int)

    fun parseUserInfo(d: ByteArray): RemoteUser {
        var n = 0
        while (n < 3 && 12 + n < d.size && d[12 + n].toInt() != 0) n++
        return RemoteUser(uidFrom(d, 4), String(d, 12, n, Charsets.US_ASCII), 1900 + u8(d, 15))
    }

    fun userAdd(uid: Long, nick: String, year: Int, month0: Int, day: Int, heightCm: Int, male: Boolean, activity: Int): ByteArray {
        val n = (nick.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' } + "   ").take(3)
        return cmd(
            USER_ADD, *uid(uid), n[0].code, n[1].code, n[2].code,
            year - 1900, month0, day, heightCm, (if (male) 0x80 else 0) or activity.coerceIn(1, 5),
        )
    }

    private fun round2(x: Double) = Math.round(x * 100) / 100.0
}
