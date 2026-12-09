package com.adrian.basculagarmin

import com.adrian.basculagarmin.ble.Protocol
import com.adrian.basculagarmin.garmin.FitWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreTest {
    private fun h(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** Pesada real de una Sanitas SBF70 (vectores de prueba de openScale). */
    private val saved = Protocol.parseSavedFrames(listOf(h("e74216035c78be58091901ba01ce01"), h("e742160468013b010d088809d0016c")))

    @Test fun parsesSavedMeasurement() {
        val m = saved.single()
        assertEquals(1551416920L, m.ts)
        assertEquals(116.45, m.weight, 0.001)
        assertEquals(442, m.impedance)
        assertEquals(46.2, m.fat, 0.001)
        assertEquals(36.0, m.water, 0.001)
        assertEquals(31.5, m.musclePct, 0.001)
        assertEquals(2184, m.bmr)
        assertEquals(36.4, m.bmi, 0.001)
    }

    /** El FIT debe salir idéntico al de python-garminconnect (FitEncoderWeight). */
    @Test fun fitMatchesGarminconnect() {
        assertEquals("0c106c00c60000002e46495440000000000603048c0404860102840202840502840001000000000000c0f67b45ffffffffffff0941000031000200028401010201ffffff42000017000cfd048603048c0704860804860202840402840502840a02840001020101020601020b0102025872db3600000000ffffffffffffffffffffffffffffffffffffffff4300001e000dfd04860002840102840202840302840402840502840702840902840801020a01020b01020d0284035872db367d2d0c12100effff4105540e20224027ffffff6c011c3b", FitWeight.encode(saved.single(), 1796817600L).hex())
    }

    @Test fun ackEchoesHeader() {
        assertEquals("e7f1421603", Protocol.ack(h("e74216035c78be58091901ba01ce01")).hex())
    }

    @Test fun userAddFrame() {
        assertEquals("e731000000000000006541445269030eb685", Protocol.userAdd(101, "adr", 2005, 3, 14, 182, true, 5).hex())
    }
}
