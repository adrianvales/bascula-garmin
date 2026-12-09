package com.adrian.basculagarmin.ble

import java.util.UUID

fun uuid16(v: Int): UUID = UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", v))
fun short(u: UUID): String = String.format("%04x", (u.mostSignificantBits shr 32) and 0xFFFF)
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
