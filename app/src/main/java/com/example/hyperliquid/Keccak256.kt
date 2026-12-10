package com.example.hyperliquid

/**
 * Pure Kotlin Ethereum Keccak-256 (original Keccak padding 0x01, NOT NIST SHA3-256 0x06).
 * Required for Hyperliquid L1 actionHash (connectionId) and EIP-712 domain/struct hashing.
 */
object Keccak256 {

    private val RC = longArrayOf(
        0x0000000000000001L, 0x0000000000008082L, -0x7fffffffffff7f76L, -0x7fffffff7fff8000L,
        0x000000000000808bL, 0x0000000080000001L, -0x7fffffff7fff7f7fL, -0x7fffffffffff7ff7L,
        0x000000000000008aL, 0x0000000000000088L, 0x0000000080008009L, 0x000000008000000aL,
        0x000000008000808bL, -0x7fffffffffffff75L, -0x7fffffffffff7f77L, -0x7fffffffffff7ffdL,
        -0x7fffffffffff7ffeL, -0x7fffffffffffff80L, 0x000000000000800aL, -0x7fffffff7ffffff6L,
        -0x7fffffff7fff7f7fL, -0x7fffffffffff7f80L, 0x0000000080000001L, -0x7fffffff7fff7ff8L
    )

    private val ROTATIONS = intArrayOf(
        0, 1, 62, 28, 27,
        36, 44, 6, 55, 20,
        3, 10, 43, 25, 39,
        41, 45, 15, 21, 8,
        18, 2, 61, 56, 14
    )

    private const val RATE_BYTES = 136 // 1088 bits for Keccak-256

    fun hash(input: ByteArray): ByteArray {
        val state = LongArray(25)

        // Pad with 0x01 ... 0x80 (Ethereum Keccak-256 padding)
        val padLen = RATE_BYTES - (input.size % RATE_BYTES)
        val padded = ByteArray(input.size + padLen)
        System.arraycopy(input, 0, padded, 0, input.size)
        padded[input.size] = 0x01
        padded[padded.size - 1] = (padded[padded.size - 1].toInt() or 0x80).toByte()

        // Absorb
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until RATE_BYTES / 8) {
                state[i] = state[i] xor bytesToLongLe(padded, offset + i * 8)
            }
            keccakF1600(state)
            offset += RATE_BYTES
        }

        // Squeeze 32 bytes
        val out = ByteArray(32)
        for (i in 0 until 4) {
            longToBytesLe(state[i], out, i * 8)
        }
        return out
    }

    fun hashUtf8(text: String): ByteArray = hash(text.toByteArray(Charsets.UTF_8))

    private fun keccakF1600(a: LongArray) {
        val b = LongArray(25)
        val c = LongArray(5)
        val d = LongArray(5)

        for (round in 0 until 24) {
            // Theta
            for (x in 0 until 5) {
                c[x] = a[x] xor a[x + 5] xor a[x + 10] xor a[x + 15] xor a[x + 20]
            }
            for (x in 0 until 5) {
                d[x] = c[(x + 4) % 5] xor rotl64(c[(x + 1) % 5], 1)
            }
            for (x in 0 until 5) {
                for (y in 0 until 25 step 5) {
                    a[x + y] = a[x + y] xor d[x]
                }
            }

            // Rho & Pi
            for (x in 0 until 5) {
                for (y in 0 until 5) {
                    val idx = x + 5 * y
                    val destIdx = y + 5 * ((2 * x + 3 * y) % 5)
                    b[destIdx] = rotl64(a[idx], ROTATIONS[idx])
                }
            }

            // Chi
            for (y in 0 until 25 step 5) {
                for (x in 0 until 5) {
                    a[x + y] = b[x + y] xor (b[(x + 1) % 5 + y].inv() and b[(x + 2) % 5 + y])
                }
            }

            // Iota
            a[0] = a[0] xor RC[round]
        }
    }

    private fun rotl64(v: Long, n: Int): Long = if (n == 0) v else (v shl n) or (v ushr (64 - n))

    private fun bytesToLongLe(src: ByteArray, off: Int): Long {
        var r = 0L
        for (i in 0 until 8) {
            r = r or ((src[off + i].toLong() and 0xFFL) shl (8 * i))
        }
        return r
    }

    private fun longToBytesLe(v: Long, dst: ByteArray, off: Int) {
        for (i in 0 until 8) {
            dst[off + i] = ((v ushr (8 * i)) and 0xFFL).toByte()
        }
    }
}
