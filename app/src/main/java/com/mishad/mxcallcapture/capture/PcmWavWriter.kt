package com.mishad.mxcallcapture.capture

import java.io.File
import java.io.RandomAccessFile

/** Writes little-endian PCM16 WAV and patches the RIFF lengths on close. */
class PcmWavWriter(file: File, private val sampleRate: Int, private val channels: Int) {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytes = 0L

    init {
        raf.setLength(0)
        raf.write(ByteArray(44))
    }

    @Synchronized
    fun write(bytes: ByteArray, length: Int) {
        if (length <= 0) return
        raf.seek(44L + dataBytes)
        raf.write(bytes, 0, length)
        dataBytes += length
    }

    @Synchronized
    fun close() {
        val byteRate = sampleRate * channels * 2
        raf.seek(0)
        raf.writeBytes("RIFF")
        writeIntLE((36 + dataBytes).toInt())
        raf.writeBytes("WAVE")
        raf.writeBytes("fmt ")
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(channels)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(channels * 2)
        writeShortLE(16)
        raf.writeBytes("data")
        writeIntLE(dataBytes.toInt())
        raf.close()
    }

    private fun writeShortLE(value: Int) {
        raf.write(value and 0xff)
        raf.write((value shr 8) and 0xff)
    }

    private fun writeIntLE(value: Int) {
        raf.write(value and 0xff)
        raf.write((value shr 8) and 0xff)
        raf.write((value shr 16) and 0xff)
        raf.write((value shr 24) and 0xff)
    }
}
