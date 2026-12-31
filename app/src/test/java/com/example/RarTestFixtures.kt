package com.example

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/** Small deterministic RAR4 stored-archive writer for local Robolectric fixtures. */
internal object RarTestFixtures {
    private val rar4ArchivePrefix = byteArrayOf(
        0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00,
        0xcf.toByte(), 0x90.toByte(), 0x73, 0x00, 0x00, 0x0d, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    )
    private val endArchiveMarker = byteArrayOf(
        0xc4.toByte(), 0x3d, 0x7b, 0x00, 0x40, 0x07, 0x00
    )

    fun rar4Stored(
        entryName: String,
        payload: ByteArray,
        passwordProtected: Boolean = false
    ): ByteArray {
        val nameBytes = entryName.toByteArray(Charsets.US_ASCII)
        require(nameBytes.isNotEmpty() && nameBytes.size < 0xffff)
        require(payload.size < Int.MAX_VALUE)

        // RAR4 file header uses a stored (method 0x30) entry and a 32-byte fixed part.
        val header = ByteArray(32 + nameBytes.size)
        header[2] = 0x74
        writeUInt16(header, 3, 0x8020 or (if (passwordProtected) 0x0004 else 0))
        writeUInt16(header, 5, header.size)
        writeUInt32(header, 7, payload.size.toLong())
        writeUInt32(header, 11, payload.size.toLong())
        header[15] = 0x02
        writeUInt32(header, 16, crc32(payload))
        writeUInt32(header, 20, 0L) // DOS timestamp
        header[24] = 0x1d
        header[25] = 0x30
        writeUInt16(header, 26, nameBytes.size)
        writeUInt32(header, 28, 0x20L)
        nameBytes.copyInto(header, destinationOffset = 32)
        writeUInt16(header, 0, (crc32(header, start = 2) and 0xffffL).toInt())

        return ByteArrayOutputStream(rar4ArchivePrefix.size + header.size + payload.size + endArchiveMarker.size)
            .apply {
                write(rar4ArchivePrefix)
                write(header)
                write(payload)
                write(endArchiveMarker)
            }
            .toByteArray()
    }

    private fun crc32(data: ByteArray, start: Int = 0): Long {
        val crc = CRC32()
        crc.update(data, start, data.size - start)
        return crc.value
    }

    private fun writeUInt16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xff).toByte()
        target[offset + 1] = ((value ushr 8) and 0xff).toByte()
    }

    private fun writeUInt32(target: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) {
            target[offset + index] = ((value ushr (index * 8)) and 0xff).toByte()
        }
    }
}
