package com.example.hyperliquid

import java.io.ByteArrayOutputStream

/**
 * Canonical MsgPack binary encoder for Hyperliquid L1 action hashing.
 * Preserves exact LinkedHashMap insertion order required by Hyperliquid L1 Phantom Agent verification.
 */
object MsgPackEncoder {

    fun encode(value: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        writeValue(value, out)
        return out.toByteArray()
    }

    private fun writeValue(value: Any?, out: ByteArrayOutputStream) {
        when (value) {
            null -> out.write(0xC0)
            is Boolean -> out.write(if (value) 0xC3 else 0xC2)
            is Int -> writeLong(value.toLong(), out)
            is Long -> writeLong(value, out)
            is String -> writeString(value, out)
            is List<*> -> writeArray(value, out)
            is Map<*, *> -> writeMap(value, out)
            else -> throw IllegalArgumentException("Unsupported MsgPack type for Hyperliquid action: ${value::class.java.simpleName}")
        }
    }

    private fun writeLong(v: Long, out: ByteArrayOutputStream) {
        when {
            v in 0..127 -> out.write(v.toInt())
            v in -32..-1 -> out.write(v.toInt() and 0xFF)
            v in 128..255 -> {
                out.write(0xCC)
                out.write(v.toInt())
            }
            v in 256..65535 -> {
                out.write(0xCD)
                out.write((v shr 8).toInt() and 0xFF)
                out.write(v.toInt() and 0xFF)
            }
            v in 65536..0xFFFFFFFFL -> {
                out.write(0xCE)
                out.write((v shr 24).toInt() and 0xFF)
                out.write((v shr 16).toInt() and 0xFF)
                out.write((v shr 8).toInt() and 0xFF)
                out.write(v.toInt() and 0xFF)
            }
            v > 0 -> {
                out.write(0xCF)
                for (shift in 56 downTo 0 step 8) {
                    out.write(((v ushr shift) and 0xFFL).toInt())
                }
            }
            v in -128..-33 -> {
                out.write(0xD0)
                out.write(v.toInt() and 0xFF)
            }
            v in -32768..-129 -> {
                out.write(0xD1)
                out.write((v shr 8).toInt() and 0xFF)
                out.write(v.toInt() and 0xFF)
            }
            v in Int.MIN_VALUE..-32769 -> {
                out.write(0xD2)
                out.write((v shr 24).toInt() and 0xFF)
                out.write((v shr 16).toInt() and 0xFF)
                out.write((v shr 8).toInt() and 0xFF)
                out.write(v.toInt() and 0xFF)
            }
            else -> {
                out.write(0xD3)
                for (shift in 56 downTo 0 step 8) {
                    out.write(((v ushr shift) and 0xFFL).toInt())
                }
            }
        }
    }

    private fun writeString(s: String, out: ByteArrayOutputStream) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val len = bytes.size
        when {
            len <= 31 -> out.write(0xA0 or len)
            len <= 0xFF -> {
                out.write(0xD9)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0xDA)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xDB)
                out.write((len shr 24) and 0xFF)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(bytes)
    }

    private fun writeArray(list: List<*>, out: ByteArrayOutputStream) {
        val len = list.size
        when {
            len <= 15 -> out.write(0x90 or len)
            len <= 0xFFFF -> {
                out.write(0xDC)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xDD)
                out.write((len shr 24) and 0xFF)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        for (item in list) {
            writeValue(item, out)
        }
    }

    private fun writeMap(map: Map<*, *>, out: ByteArrayOutputStream) {
        val len = map.size
        when {
            len <= 15 -> out.write(0x80 or len)
            len <= 0xFFFF -> {
                out.write(0xDE)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0xDF)
                out.write((len shr 24) and 0xFF)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        for ((k, v) in map) {
            writeValue(k, out)
            writeValue(v, out)
        }
    }
}
