package com.example.hyperliquid

import java.math.BigInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class EcdsaSignature(
    val r: BigInteger,
    val s: BigInteger,
    val v: Int // 27 or 28
) {
    fun rHex(): String = "0x" + r.toString(16).padStart(64, '0')
    fun sHex(): String = "0x" + s.toString(16).padStart(64, '0')
}

/**
 * Pure Kotlin secp256k1 ECDSA Signer with RFC 6979 deterministic k, EIP-2 low-S normalization,
 * recovery ID (v = 27/28), and Ethereum address derivation.
 */
object Secp256k1Signer {

    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val HALF_N = N.shiftRight(1)
    private val GX = BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)
    private val GY = BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)
    private val THREE = BigInteger.valueOf(3)

    private data class Point(val x: BigInteger, val y: BigInteger, val isInfinity: Boolean = false) {
        companion object {
            val INFINITY = Point(BigInteger.ZERO, BigInteger.ZERO, true)
        }
    }

    private val G = Point(GX, GY)

    fun isValidPrivateKey(hex: String): Boolean {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return false
        }
        val d = BigInteger(clean, 16)
        return d > BigInteger.ZERO && d < N
    }

    fun deriveEthereumAddress(privateKeyHex: String): String {
        val clean = privateKeyHex.trim().removePrefix("0x").removePrefix("0X")
        val d = BigInteger(clean, 16)
        val pub = multiply(G, d)
        val pubBytes = ByteArray(64)
        val xBytes = toFixed32(pub.x)
        val yBytes = toFixed32(pub.y)
        System.arraycopy(xBytes, 0, pubBytes, 0, 32)
        System.arraycopy(yBytes, 0, pubBytes, 32, 32)
        val hash = Keccak256.hash(pubBytes)
        val addrBytes = hash.copyOfRange(12, 32)
        return "0x" + addrBytes.joinToString("") { "%02x".format(it) }
    }

    fun signHash(msgHash32: ByteArray, privateKeyHex: String): EcdsaSignature {
        require(msgHash32.size == 32) { "Hash must be 32 bytes" }
        val clean = privateKeyHex.trim().removePrefix("0x").removePrefix("0X")
        val d = BigInteger(clean, 16)
        val z = BigInteger(1, msgHash32)

        val k = generateDeterministicK(d, msgHash32)
        val rPoint = multiply(G, k)
        val r = rPoint.x.mod(N)
        require(r != BigInteger.ZERO) { "Invalid r=0" }

        var s = k.modInverse(N).multiply(z.add(r.multiply(d))).mod(N)
        require(s != BigInteger.ZERO) { "Invalid s=0" }

        var recId = (if (rPoint.y.testBit(0)) 1 else 0) or (if (rPoint.x >= N) 2 else 0)

        // EIP-2 low-S normalization
        if (s > HALF_N) {
            s = N.subtract(s)
            recId = recId xor 1
        }

        return EcdsaSignature(r = r, s = s, v = 27 + recId)
    }

    /**
     * RFC 6979 deterministic k generation using HMAC-SHA256.
     */
    private fun generateDeterministicK(privateKey: BigInteger, hash32: ByteArray): BigInteger {
        val x = toFixed32(privateKey)
        val h1 = toFixed32(BigInteger(1, hash32).mod(N))

        var v = ByteArray(32) { 0x01 }
        var k = ByteArray(32) { 0x00 }

        k = hmacSha256(k, v + byteArrayOf(0x00) + x + h1)
        v = hmacSha256(k, v)
        k = hmacSha256(k, v + byteArrayOf(0x01) + x + h1)
        v = hmacSha256(k, v)

        while (true) {
            v = hmacSha256(k, v)
            val candidate = BigInteger(1, v)
            if (candidate >= BigInteger.ONE && candidate < N) {
                return candidate
            }
            k = hmacSha256(k, v + byteArrayOf(0x00))
            v = hmacSha256(k, v)
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun multiply(point: Point, scalar: BigInteger): Point {
        var result = Point.INFINITY
        var addend = point
        var k = scalar
        while (k > BigInteger.ZERO) {
            if (k.testBit(0)) {
                result = add(result, addend)
            }
            addend = doublePoint(addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun add(p1: Point, p2: Point): Point {
        if (p1.isInfinity) return p2
        if (p2.isInfinity) return p1
        if (p1.x == p2.x) {
            return if (p1.y == p2.y) doublePoint(p1) else Point.INFINITY
        }
        val num = p2.y.subtract(p1.y).mod(P)
        val den = p2.x.subtract(p1.x).mod(P)
        val lambda = num.multiply(den.modInverse(P)).mod(P)
        val x3 = lambda.multiply(lambda).subtract(p1.x).subtract(p2.x).mod(P)
        val y3 = lambda.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
        return Point(x3, y3)
    }

    private fun doublePoint(p: Point): Point {
        if (p.isInfinity || p.y == BigInteger.ZERO) return Point.INFINITY
        val num = THREE.multiply(p.x).multiply(p.x).mod(P)
        val den = p.y.shiftLeft(1).mod(P)
        val lambda = num.multiply(den.modInverse(P)).mod(P)
        val x3 = lambda.multiply(lambda).subtract(p.x.shiftLeft(1)).mod(P)
        val y3 = lambda.multiply(p.x.subtract(x3)).subtract(p.y).mod(P)
        return Point(x3, y3)
    }

    fun toFixed32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(32)
        if (raw.size == 32) return raw
        if (raw.size > 32) {
            System.arraycopy(raw, raw.size - 32, out, 0, 32)
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
        }
        return out
    }
}
