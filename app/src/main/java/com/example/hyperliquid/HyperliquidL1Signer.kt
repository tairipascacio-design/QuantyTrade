package com.example.hyperliquid

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Official Hyperliquid L1 Phantom Agent EIP-712 Signer & Wire Precision Formatter.
 * Follows exact Hyperliquid specs:
 * 1. MsgPack encode action (strict key ordering).
 * 2. Append uint64_be(nonce) + vault flag (0x00 or 0x01 + 20-byte vault address).
 * 3. connectionId = keccak256(bytes).
 * 4. EIP-712 Domain(name="Exchange", version="1", chainId=1337, verifyingContract=0x000...000).
 * 5. Agent(source="a"|"b", connectionId=bytes32).
 * 6. Sign EIP-712 digest with API Wallet private key.
 */
object HyperliquidL1Signer {

    private val EIP712_DOMAIN_TYPEHASH = Keccak256.hashUtf8(
        "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)"
    )
    private val AGENT_TYPEHASH = Keccak256.hashUtf8(
        "Agent(string source,bytes32 connectionId)"
    )
    private val EXCHANGE_NAME_HASH = Keccak256.hashUtf8("Exchange")
    private val VERSION_HASH = Keccak256.hashUtf8("1")

    private val DOMAIN_SEPARATOR: ByteArray by lazy {
        val encoded = ByteArrayOutputStream()
        encoded.write(EIP712_DOMAIN_TYPEHASH)
        encoded.write(EXCHANGE_NAME_HASH)
        encoded.write(VERSION_HASH)
        encoded.write(Secp256k1Signer.toFixed32(BigInteger.valueOf(1337L)))
        encoded.write(ByteArray(32)) // verifyingContract = 0x0000...0000
        Keccak256.hash(encoded.toByteArray())
    }

    /**
     * Hyperliquid wire string formatting: strips trailing zeros and normalizes "-0" -> "0".
     */
    fun floatToWire(value: Double): String {
        val bd = BigDecimal.valueOf(value)
            .setScale(8, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        val plain = if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
        return if (plain == "-0") "0" else plain
    }

    /**
     * Dynamic Perp price formatter adhering to Hyperliquid rules:
     * - Max 5 significant figures (integers always allowed)
     * - Max (6 - szDecimals) decimal places for Perps
     */
    fun formatPerpPrice(price: Double, szDecimals: Int): String {
        if (price <= 0.0) return "0"
        val maxDecimals = (6 - szDecimals).coerceIn(0, 6)
        val sigRounded = BigDecimal.valueOf(price).round(MathContext(5, RoundingMode.HALF_UP))
        val clamped = sigRounded.setScale(maxDecimals, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (clamped.compareTo(BigDecimal.ZERO) == 0) "0" else clamped.toPlainString()
    }

    /**
     * Dynamic Perp size formatter adhering strictly to Hyperliquid metadata szDecimals.
     */
    fun formatPerpSize(size: Double, szDecimals: Int): String {
        if (size <= 0.0) return "0"
        val floored = BigDecimal.valueOf(size)
            .setScale(szDecimals.coerceIn(0, 8), RoundingMode.DOWN)
            .stripTrailingZeros()
        return if (floored.compareTo(BigDecimal.ZERO) == 0) "0" else floored.toPlainString()
    }

    /**
     * Computes dynamic tickSize for a Perp asset from current mark price and szDecimals.
     */
    fun computeDynamicTickSize(markPrice: Double, szDecimals: Int): Double {
        val maxDecimals = (6 - szDecimals).coerceIn(0, 6)
        if (markPrice <= 0.0) return Math.pow(10.0, -maxDecimals.toDouble())
        val magnitude = kotlin.math.floor(kotlin.math.log10(markPrice)).toInt()
        val sigDecimals = (4 - magnitude).coerceIn(0, maxDecimals)
        return Math.pow(10.0, -sigDecimals.toDouble())
    }

    fun computeActionHash(
        action: LinkedHashMap<String, Any?>,
        nonce: Long,
        vaultAddress: String? = null
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MsgPackEncoder.encode(action))

        // uint64 big-endian nonce
        for (shift in 56 downTo 0 step 8) {
            out.write(((nonce ushr shift) and 0xFFL).toInt())
        }

        val cleanVault = vaultAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanVault == null) {
            out.write(0x00)
        } else {
            out.write(0x01)
            out.write(hexAddressToBytes20(cleanVault))
        }

        return Keccak256.hash(out.toByteArray())
    }

    fun computeEip712Digest(connectionId: ByteArray, isMainnet: Boolean): ByteArray {
        require(connectionId.size == 32)
        val sourceStr = if (isMainnet) "a" else "b"
        val structData = ByteArrayOutputStream()
        structData.write(AGENT_TYPEHASH)
        structData.write(Keccak256.hashUtf8(sourceStr))
        structData.write(connectionId)
        val structHash = Keccak256.hash(structData.toByteArray())

        val digestInput = ByteArrayOutputStream()
        digestInput.write(0x19)
        digestInput.write(0x01)
        digestInput.write(DOMAIN_SEPARATOR)
        digestInput.write(structHash)
        return Keccak256.hash(digestInput.toByteArray())
    }

    fun signL1Action(
        privateKeyHex: String,
        action: LinkedHashMap<String, Any?>,
        nonce: Long,
        isMainnet: Boolean = true,
        vaultAddress: String? = null
    ): EcdsaSignature {
        val connectionId = computeActionHash(action, nonce, vaultAddress)
        val digest = computeEip712Digest(connectionId, isMainnet)
        return Secp256k1Signer.signHash(digest, privateKeyHex)
    }

    private fun hexAddressToBytes20(hex: String): ByteArray {
        val clean = hex.removePrefix("0x").removePrefix("0X").lowercase()
        require(clean.length == 40) { "Vault address must be 20 bytes (40 hex chars)" }
        val bytes = ByteArray(20)
        for (i in 0 until 20) {
            bytes[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return bytes
    }
}
