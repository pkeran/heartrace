package app.freebudsfinder.bluetooth

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException

class HuaweiSppTest {
    @Test fun encodesUpstreamBatteryRequestExactly() {
        assertArrayEquals(hex("5a0009000108010002000300fbb9"), HuaweiSpp.batteryQuery())
    }

    @Test fun decodesUpstreamTwsAndLegacyFrames() {
        val tws = checkNotNull(HuaweiSpp.battery(HuaweiSpp.decode(hex("5a0014000108010140020310203003030001000402140a1461"))))
        assertEquals(16, tws.left)
        assertEquals(32, tws.right)
        assertEquals(48, tws.box)
        assertEquals(64, tws.overall)
        val legacy = checkNotNull(HuaweiSpp.battery(HuaweiSpp.decode(hex("5a0009000108010140030100ed2e"))))
        assertEquals(64, legacy.overall)
        assertNull(legacy.left)
    }

    @Test fun verifiesCrcAndRejectsAllTruncations() {
        assertEquals(0x31c3, HuaweiSpp.crc16("123456789".toByteArray(Charsets.US_ASCII)))
        val good = HuaweiSpp.batteryQuery()
        val flipped = good.clone().apply { this[6] = (this[6].toInt() xor 1).toByte() }
        assertThrows(SppFrameException::class.java) { HuaweiSpp.decode(flipped) }
        for (size in good.indices) {
            assertThrows(SppFrameException::class.java) { HuaweiSpp.decode(good.copyOf(size)) }
        }
    }

    @Test fun rejectsOverrunningTlvEvenWithValidCrc() {
        val content = hex("5a00060001080105ff")
        val crc = HuaweiSpp.crc16(content)
        assertThrows(SppFrameException::class.java) { HuaweiSpp.decode(content + byteArrayOf((crc shr 8).toByte(), crc.toByte())) }
    }

    @Test fun readsMultipleFramesFromAStreamAndSkipsNoise() {
        val input = ByteArrayInputStream(hex("00ff02") + HuaweiSpp.batteryQuery() + HuaweiSpp.encode(SppPacket(0xff07, emptyMap())))
        assertEquals(0x0108, HuaweiSpp.readFrame(input).command)
        assertEquals(0xff07, HuaweiSpp.readFrame(input).command)
        assertThrows(EOFException::class.java) { HuaweiSpp.readFrame(input) }
    }

    @Test fun treatsUnavailableBatterySentinelsAsMissing() {
        val reading = HuaweiSpp.battery(SppPacket(0x0127, mapOf(2 to byteArrayOf(0, 100, 0xff.toByte()))))!!
        assertEquals(0, reading.left)
        assertEquals(100, reading.right)
        assertNull(reading.box)
        assertNull(HuaweiSpp.battery(SppPacket(0x0109, mapOf(1 to byteArrayOf(10)))))
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
