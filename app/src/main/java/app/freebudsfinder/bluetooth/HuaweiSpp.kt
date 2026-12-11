package app.freebudsfinder.bluetooth

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

internal class SppPacket(val command: Int, val parameters: Map<Int, ByteArray>)
internal class SppFrameException : IOException()
internal class BudBattery(val overall: Int?, val left: Int?, val right: Int?, val box: Int?)

/** Frame format and battery message adapted from OpenFreebuds (GPL-3.0). */
internal object HuaweiSpp {
    private const val magic = 0x5a
    private const val batteryRead = 0x0108
    private const val batteryNotify = 0x0127

    fun batteryQuery(): ByteArray = encode(SppPacket(batteryRead, (1..3).associateWith { byteArrayOf() }))

    fun encode(packet: SppPacket): ByteArray {
        require(packet.command in 0..0xffff)
        require(packet.parameters.all { (tag, value) -> tag in 0..255 && value.size <= 255 })
        val length = 3 + packet.parameters.values.sumOf { 2 + it.size }
        require(length <= 0xffff)
        val output = ByteArrayOutputStream(length + 5)
        output.write(magic)
        output.write(length shr 8)
        output.write(length and 255)
        output.write(0)
        output.write(packet.command shr 8)
        output.write(packet.command and 255)
        for ((tag, value) in packet.parameters) {
            output.write(tag)
            output.write(value.size)
            output.write(value)
        }
        val body = output.toByteArray()
        val crc = crc16(body)
        return body + byteArrayOf((crc shr 8).toByte(), crc.toByte())
    }

    fun decode(frame: ByteArray): SppPacket {
        if (frame.size < 8 || frame.u8(0) != magic || frame.u8(3) != 0) throw SppFrameException()
        val end = ((frame.u8(1) shl 8) or frame.u8(2)) + 3
        if (end + 2 != frame.size || crc16(frame, end) != ((frame.u8(end) shl 8) or frame.u8(end + 1))) {
            throw SppFrameException()
        }
        val parameters = linkedMapOf<Int, ByteArray>()
        var cursor = 6
        while (cursor < end) {
            if (end - cursor < 2) throw SppFrameException()
            val tag = frame.u8(cursor++)
            val size = frame.u8(cursor++)
            if (size > end - cursor) throw SppFrameException()
            parameters[tag] = frame.copyOfRange(cursor, cursor + size)
            cursor += size
        }
        return SppPacket((frame.u8(4) shl 8) or frame.u8(5), parameters)
    }

    fun readFrame(input: InputStream): SppPacket {
        repeat(4096) {
            val first = input.read()
            if (first < 0) throw EOFException()
            if (first != magic) return@repeat
            val high = input.read()
            val low = input.read()
            if (high < 0 || low < 0) throw EOFException()
            val length = high * 256 + low
            if (length < 3) throw SppFrameException()
            val frame = ByteArray(length + 5)
            frame[0] = first.toByte()
            frame[1] = high.toByte()
            frame[2] = low.toByte()
            var index = 3
            while (index < frame.size) {
                val count = input.read(frame, index, frame.size - index)
                if (count <= 0) throw EOFException()
                index += count
            }
            return decode(frame)
        }
        throw SppFrameException()
    }

    fun battery(packet: SppPacket): BudBattery? {
        if (packet.command !in setOf(batteryRead, batteryNotify)) return null
        val total = packet.parameters[1]?.takeIf { it.size == 1 }?.batteryPercent(0)
        val parts = packet.parameters[2]?.takeIf { it.size == 3 }
        val left = parts?.batteryPercent(0)
        val right = parts?.batteryPercent(1)
        val box = parts?.batteryPercent(2)
        if (total == null && left == null && right == null && box == null) return null
        return BudBattery(total, left, right, box)
    }

    fun crc16(data: ByteArray, end: Int = data.size): Int {
        var crc = 0
        for (i in 0 until end) {
            crc = crc xor (data.u8(i) shl 8)
            repeat(8) { crc = ((crc shl 1) xor (if (crc and 0x8000 != 0) 0x1021 else 0)) and 0xffff }
        }
        return crc
    }

    private fun ByteArray.u8(index: Int) = this[index].toInt() and 255
    private fun ByteArray.batteryPercent(index: Int) = u8(index).takeIf { it <= 100 }
}
