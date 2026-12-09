package com.adrian.basculagarmin.ble

import java.util.Calendar
import java.util.TimeZone

/**
 * Perfil Bluetooth estándar de báscula (Weight Scale 0x181D, Body Composition
 * 0x181B, User Data 0x181C) con las extensiones de Beurer en el servicio 0xFFFF.
 * Lo usan la Silvercrest SBF76/SBF77 y la Beurer BF950.
 * Basado en StandardWeightProfileHandler / StandardBeurerSanitasHandler de openScale (GPL-3.0).
 */
object StandardProtocol {
    // Servicios
    val SVC_WEIGHT = uuid16(0x181D)
    val SVC_BODY = uuid16(0x181B)
    val SVC_USER = uuid16(0x181C)
    val SVC_TIME = uuid16(0x1805)
    val SVC_BATTERY = uuid16(0x180F)
    val SVC_BEURER = uuid16(0xFFFF)

    // Características
    val CHR_WEIGHT = uuid16(0x2A9D)
    val CHR_BODY = uuid16(0x2A9C)
    val CHR_UCP = uuid16(0x2A9F)          // User Control Point
    val CHR_CHANGE_INC = uuid16(0x2A99)
    val CHR_DOB = uuid16(0x2A85)
    val CHR_GENDER = uuid16(0x2A8C)
    val CHR_HEIGHT = uuid16(0x2A8E)
    val CHR_TIME = uuid16(0x2A2B)
    val CHR_BATTERY = uuid16(0x2A19)
    val CHR_USER_LIST = uuid16(0x0001)    // Beurer: lista de usuarios
    val CHR_INITIALS = uuid16(0x0002)
    val CHR_ACTIVITY = uuid16(0x0004)
    val CHR_TAKE_MEAS = uuid16(0x0006)

    const val UCP_REGISTER = 0x01
    const val UCP_CONSENT = 0x02
    const val UCP_RESPONSE = 0x20
    const val RESULT_OK = 0x01
    const val RESULT_FAILED = 0x04
    const val RESULT_NOT_AUTHORIZED = 0x05

    private fun u8(b: ByteArray, o: Int) = b[o].toInt() and 0xFF
    private fun u16(b: ByteArray, o: Int) = u8(b, o) or (u8(b, o + 1) shl 8)

    fun register(consent: Int) = byteArrayOf(UCP_REGISTER.toByte(), (consent and 0xFF).toByte(), ((consent shr 8) and 0xFF).toByte())
    fun consent(index: Int, consent: Int) =
        byteArrayOf(UCP_CONSENT.toByte(), index.toByte(), (consent and 0xFF).toByte(), ((consent shr 8) and 0xFF).toByte())

    /** Respuesta del User Control Point: (operación pedida, resultado, parámetro). */
    data class UcpResponse(val op: Int, val result: Int, val param: Int?)
    fun parseUcp(d: ByteArray): UcpResponse? =
        if (d.size >= 3 && u8(d, 0) == UCP_RESPONSE) UcpResponse(u8(d, 1), u8(d, 2), if (d.size >= 4) u8(d, 3) else null) else null

    fun currentTime(cal: Calendar = Calendar.getInstance()): ByteArray {
        val y = cal.get(Calendar.YEAR)
        val dow = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 // 1=lunes
        return byteArrayOf((y and 0xFF).toByte(), ((y shr 8) and 0xFF).toByte(), (cal.get(Calendar.MONTH) + 1).toByte(),
            cal.get(Calendar.DAY_OF_MONTH).toByte(), cal.get(Calendar.HOUR_OF_DAY).toByte(), cal.get(Calendar.MINUTE).toByte(),
            cal.get(Calendar.SECOND).toByte(), dow.toByte(), 0, 0)
    }

    fun dob(year: Int, month: Int, day: Int) = byteArrayOf((year and 0xFF).toByte(), ((year shr 8) and 0xFF).toByte(), month.toByte(), day.toByte())
    fun height(cm: Int) = byteArrayOf((cm and 0xFF).toByte(), ((cm shr 8) and 0xFF).toByte())

    /** Usuario en la lista Beurer (FFFF/0001). null si es un marco de estado. */
    data class ListUser(val index: Int, val initials: String, val year: Int, val month: Int, val day: Int, val heightCm: Int, val male: Boolean, val activity: Int)

    /** 1 = lista completa, 2 = no hay usuarios, null = es un usuario. */
    fun listStatus(d: ByteArray): Int? = if (d.isNotEmpty() && (u8(d, 0) == 1 || u8(d, 0) == 2) && d.size < 12) u8(d, 0) else null

    fun parseListUser(d: ByteArray): ListUser? {
        if (d.size < 12) return null
        val raw = d.copyOfRange(2, 5)
        val ini = if (raw.all { it == 0xFF.toByte() }) "" else String(raw, Charsets.US_ASCII).filter { it.isLetterOrDigit() }.take(3)
        return ListUser(u8(d, 1), ini, u16(d, 5), u8(d, 7), u8(d, 8), u8(d, 9), u8(d, 10) == 0, u8(d, 11))
    }

    /** Medición parcial: el peso llega por 2A9D y la composición por 2A9C. */
    data class Part(
        val ts: Long? = null, val user: Int? = null, val weight: Double? = null, val bmi: Double? = null,
        val fat: Double? = null, val bmrKcal: Int? = null, val musclePct: Double? = null, val muscleKg: Double? = null,
        val softLean: Double? = null, val waterKg: Double? = null, val impedance: Double? = null,
    )

    private fun mass(raw: Int, kg: Boolean) = if (kg) raw * 0.005 else raw * 0.01 * 0.45359237

    private fun dateTime(b: ByteArray, o: Int, tz: TimeZone): Long? {
        val y = u16(b, o); val mo = u8(b, o + 2); val d = u8(b, o + 3)
        if (y == 0 || mo == 0 || d == 0) return null
        return try {
            Calendar.getInstance(tz).apply {
                clear(); isLenient = false
                set(y, mo - 1, d, u8(b, o + 4), u8(b, o + 5), u8(b, o + 6))
            }.timeInMillis / 1000
        } catch (e: IllegalArgumentException) { null }
    }

    fun parseWeight(v: ByteArray, tz: TimeZone = TimeZone.getDefault()): Part? {
        if (v.size < 3) return null
        var o = 0
        val f = u8(v, o); o += 1
        val kg = f and 0x01 == 0
        val w = mass(u16(v, o), kg); o += 2
        var ts: Long? = null; var user: Int? = null; var bmi: Double? = null
        if (f and 0x02 != 0 && v.size >= o + 7) { ts = dateTime(v, o, tz); o += 7 }
        if (f and 0x04 != 0 && v.size >= o + 1) { user = u8(v, o); o += 1 }
        if (f and 0x08 != 0 && v.size >= o + 4) { bmi = u16(v, o) * 0.1; o += 4 }
        return Part(ts = ts, user = user, weight = w, bmi = bmi)
    }

    fun parseBody(v: ByteArray, tz: TimeZone = TimeZone.getDefault()): Part? {
        if (v.size < 4) return null
        var o = 0
        val f = u16(v, o); o += 2
        val kg = f and 0x0001 == 0
        val fat = u16(v, o) * 0.1; o += 2
        fun has(bit: Int, n: Int) = f and bit != 0 && v.size >= o + n
        var ts: Long? = null; var user: Int? = null; var bmr: Int? = null; var mPct: Double? = null; var mKg: Double? = null
        var soft: Double? = null; var water: Double? = null; var imp: Double? = null; var w: Double? = null
        if (has(0x0002, 7)) { ts = dateTime(v, o, tz); o += 7 }
        if (has(0x0004, 1)) { user = u8(v, o); o += 1 }
        if (has(0x0008, 2)) { bmr = Math.round(u16(v, o) / 4.1868).toInt(); o += 2 }   // kJ -> kcal
        if (has(0x0010, 2)) { mPct = u16(v, o) * 0.1; o += 2 }
        if (has(0x0020, 2)) { mKg = mass(u16(v, o), kg); o += 2 }
        if (has(0x0040, 2)) { o += 2 }                                               // masa libre de grasa
        if (has(0x0080, 2)) { soft = mass(u16(v, o), kg); o += 2 }
        if (has(0x0100, 2)) { water = mass(u16(v, o), kg); o += 2 }
        if (has(0x0200, 2)) { imp = u16(v, o) * 0.1; o += 2 }
        if (has(0x0400, 2)) { w = mass(u16(v, o), kg); o += 2 }
        return Part(ts = ts, user = user, weight = w, fat = fat, bmrKcal = bmr, musclePct = mPct, muscleKg = mKg,
            softLean = soft, waterKg = water, impedance = imp)
    }
}
