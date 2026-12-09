package com.adrian.basculagarmin

import com.adrian.basculagarmin.ble.StandardMerger
import com.adrian.basculagarmin.ble.StandardProtocol
import com.adrian.basculagarmin.data.Measurement
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

/** SBF76/SBF77: perfil estándar de báscula (marcos construidos según la especificación Bluetooth). */
class StandardTest {
    private fun h(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val utc = TimeZone.getTimeZone("UTC")
    // 75,40 kg · 2026-12-09 08:30:00 · usuario 3 · IMC 23,3 · altura 1,800 m
    private val wss = h("0ee83aea070c09081e0003e9000807")
    // grasa 15,2 % · misma hora · usuario 3 · BMR 7536 kJ · músculo 45,0 % · magra blanda 60 kg · agua 44 kg · 500,0 Ω
    private val bcs = h("9e039800ea070c09081e0003" + "701d" + "c201" + "e02e" + "6022" + "8813")

    @Test fun parsesWeight() {
        val p = StandardProtocol.parseWeight(wss, utc)!!
        assertEquals(75.40, p.weight!!, 0.001)
        assertEquals(1796805000L, p.ts)
        assertEquals(3, p.user)
        assertEquals(23.3, p.bmi!!, 0.001)
    }

    @Test fun mergesWeightAndBody() {
        val out = mutableListOf<Measurement>()
        val m = StandardMerger({ 3 }, 180, { 0L }) { out += it }
        m.onWeight(StandardProtocol.parseWeight(wss, utc)!!)
        m.onBody(StandardProtocol.parseBody(bcs, utc)!!)
        val r = out.single()
        assertEquals(1796805000L, r.ts)
        assertEquals(75.40, r.weight, 0.001)
        assertEquals(15.2, r.fat, 0.001)
        assertEquals(58.4, r.water, 0.001)
        assertEquals(45.0, r.musclePct, 0.001)
        assertEquals(3.94, r.bone, 0.001)
        assertEquals(1800, r.bmr)
        assertEquals(500, r.impedance)
        assertEquals(23.3, r.bmi, 0.001)
    }

    @Test fun ignoresOtherUsers() {
        val out = mutableListOf<Measurement>()
        val m = StandardMerger({ 1 }, 180, { 0L }) { out += it }
        m.onWeight(StandardProtocol.parseWeight(wss, utc)!!)
        m.flush()
        assertEquals(0, out.size)
    }

    @Test fun weightOnlyIsKept() {
        val out = mutableListOf<Measurement>()
        val m = StandardMerger({ 3 }, 180, { 0L }) { out += it }
        m.onWeight(StandardProtocol.parseWeight(wss, utc)!!)
        m.flush()
        assertEquals(75.40, out.single().weight, 0.001)
        assertEquals(0.0, out.single().fat, 0.001)
    }

    @Test fun userListAndUcp() {
        val u = StandardProtocol.parseListUser(h("0003414452ea07040eb60005"))!!
        assertEquals(3, u.index); assertEquals("ADR", u.initials); assertEquals(2026, u.year); assertEquals(182, u.heightCm)
        assertEquals(1, StandardProtocol.listStatus(h("01")))
        assertEquals(null, StandardProtocol.listStatus(h("0003414452ea07040eb60005")))
        val r = StandardProtocol.parseUcp(h("20010104"))!!
        assertEquals(1, r.op); assertEquals(1, r.result); assertEquals(4, r.param)
        assertEquals("02031027", StandardProtocol.consent(3, 10000 - 10000 + 0x2710).joinToString("") { "%02x".format(it) })
    }
}
