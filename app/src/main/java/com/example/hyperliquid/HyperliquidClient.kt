package com.example.hyperliquid

import android.util.Log
import com.example.BuildConfig
import com.example.core.Candle
import com.example.core.ExchangePrecision
import com.example.core.HyperliquidAssetMeta
import com.example.core.HyperliquidWalletStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.pow

data class ExchangeActionResponse(
    val success: Boolean,
    val oid: Long? = null,
    val status: String = "",
    val error: String? = null
)

data class AccountStateSnapshot(
    val equityUsd: Double,
    val withdrawableUsd: Double,
    val totalMarginUsedUsd: Double,
    val livePositionCount: Int
)

/**
 * 100% Native Hyperliquid L1 Perps REST Client (/info + /exchange).
 * Uses API Wallet (Agent Wallet) credentials injected securely from .env via BuildConfig.
 * Dynamically resolves assetIndex, szDecimals, and tickSize from Hyperliquid L1 metadata.
 */
class HyperliquidClient(
    @Volatile var isMainnet: Boolean = true
) {
    private val jsonMedia = "application/json".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val lastNonce = AtomicLong(System.currentTimeMillis())

    private fun baseUrl(): String =
        if (isMainnet) "https://api.hyperliquid.xyz" else "https://api.hyperliquid-testnet.xyz"

    private fun nextNonce(): Long {
        while (true) {
            val prev = lastNonce.get()
            val candidate = maxOf(System.currentTimeMillis(), prev + 1L)
            if (lastNonce.compareAndSet(prev, candidate)) return candidate
        }
    }

    private fun isValidEthAddress(addr: String): Boolean {
        if (!addr.startsWith("0x") || addr.length != 42) return false
        return addr.substring(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    fun getWalletStatus(): HyperliquidWalletStatus {
        val privKey = BuildConfig.HYPERLIQUID_API_WALLET_PRIVATE_KEY.trim()
        val rawAccount = BuildConfig.HYPERLIQUID_ACCOUNT_ADDRESS.trim()
        val rawVault = BuildConfig.HYPERLIQUID_VAULT_ADDRESS.trim()
        val accountAddr = rawAccount.takeIf { isValidEthAddress(it) }.orEmpty()
        val vaultAddr = rawVault.takeIf { isValidEthAddress(it) }.orEmpty()
        val keyValid = Secp256k1Signer.isValidPrivateKey(privKey)
        val agentAddress = if (keyValid) {
            runCatching { Secp256k1Signer.deriveEthereumAddress(privKey) }.getOrDefault("")
        } else ""
        return HyperliquidWalletStatus(
            apiWalletConfigured = keyValid,
            agentAddress = agentAddress,
            masterAccountAddress = accountAddr,
            vaultAddress = vaultAddr,
            networkLabel = if (isMainnet) "HYPERLIQUID L1 MAINNET" else "HYPERLIQUID L1 TESTNET"
        )
    }

    /**
     * Dynamically fetches the ENTIRE Hyperliquid L1 Perps universe via POST /info {"type":"metaAndAssetCtxs"}.
     * Returns assetIndex, szDecimals, tickSize, maxLeverage, markPx, oraclePx, prevDayPx, funding, OI (USD), and 24h volume.
     * Prohibits hardcoded decimals.
     */
    fun fetchAllPerpAssetsMetaAndCtxs(): List<HyperliquidAssetMeta> {
        return try {
            val req = Request.Builder()
                .url("${baseUrl()}/info")
                .post("""{"type":"metaAndAssetCtxs"}""".toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONArray(resp.body?.string() ?: "[]")
                if (arr.length() < 2) return emptyList()
                val universe = arr.getJSONObject(0).getJSONArray("universe")
                val ctxs = arr.getJSONArray(1)
                val count = minOf(universe.length(), ctxs.length())
                val out = ArrayList<HyperliquidAssetMeta>(count)
                for (i in 0 until count) {
                    val asset = universe.getJSONObject(i)
                    if (asset.optBoolean("isDelisted", false)) continue
                    val name = asset.optString("name").trim()
                    if (name.isEmpty()) continue
                    val szDecimals = asset.optInt("szDecimals", 3)
                    val maxLev = asset.optInt("maxLeverage", 20)
                    val ctx = ctxs.getJSONObject(i)
                    val markPx = ctx.optString("markPx", "0").toDoubleOrNull() ?: 0.0
                    val oraclePx = ctx.optString("oraclePx", "0").toDoubleOrNull() ?: markPx
                    val prevDayPx = ctx.optString("prevDayPx", "0").toDoubleOrNull() ?: markPx
                    val fundingHourly = (ctx.optString("funding", "0").toDoubleOrNull() ?: 0.0) * 100.0
                    val oi = ctx.optString("openInterest", "0").toDoubleOrNull() ?: 0.0
                    val refPx = if (markPx > 0.0) markPx else oraclePx
                    val oiUsd = oi * refPx
                    val dayNtlVlm = ctx.optString("dayNtlVlm", "0").toDoubleOrNull() ?: 0.0
                    val tickSize = HyperliquidL1Signer.computeDynamicTickSize(refPx, szDecimals)
                    val stepSize = 10.0.pow(-szDecimals.toDouble())
                    out.add(
                        HyperliquidAssetMeta(
                            coin = name,
                            assetIndex = i,
                            szDecimals = szDecimals,
                            maxLeverage = maxLev,
                            precision = ExchangePrecision(tickSize = tickSize, stepSize = stepSize),
                            markPx = markPx,
                            oraclePx = oraclePx,
                            prevDayPx = prevDayPx,
                            fundingHourlyPct = fundingHourly,
                            openInterest = oi,
                            openInterestUsd = oiUsd,
                            dayNotionalVolumeUsd = dayNtlVlm
                        )
                    )
                }
                out
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchAllPerpAssetsMetaAndCtxs error: ${e.message}")
            emptyList()
        }
    }

    /**
     * Dynamically fetches a single Hyperliquid Perp asset metadata & context.
     */
    fun fetchAssetMetaAndCtx(coin: String): HyperliquidAssetMeta? {
        return fetchAllPerpAssetsMetaAndCtxs().firstOrNull { it.coin.equals(coin, ignoreCase = true) }
    }

    /**
     * Fetches native Hyperliquid L1 candles via /info candleSnapshot.
     */
    fun fetchCandleSnapshot(coin: String, interval: String, bars: Int): List<Candle> {
        return try {
            val intervalMs = when (interval) {
                "1m" -> 60_000L
                "5m" -> 300_000L
                "15m" -> 900_000L
                "1h" -> 3_600_000L
                else -> 300_000L
            }
            val endTime = System.currentTimeMillis()
            val startTime = endTime - (intervalMs * bars)
            val body = JSONObject().apply {
                put("type", "candleSnapshot")
                put("req", JSONObject().apply {
                    put("coin", coin)
                    put("interval", interval)
                    put("startTime", startTime)
                    put("endTime", endTime)
                })
            }
            val req = Request.Builder()
                .url("${baseUrl()}/info")
                .post(body.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONArray(resp.body?.string() ?: "[]")
                val result = ArrayList<Candle>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    result.add(
                        Candle(
                            openTimeMs = obj.optLong("t"),
                            open = obj.optString("o", "0").toDouble(),
                            high = obj.optString("h", "0").toDouble(),
                            low = obj.optString("l", "0").toDouble(),
                            close = obj.optString("c", "0").toDouble(),
                            volume = obj.optString("v", "0").toDouble(),
                            isClosed = i < arr.length() - 1
                        )
                    )
                }
                result
            }
        } catch (e: Exception) {
            Log.w(TAG, "candleSnapshot($interval) error: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetches real on-chain Hyperliquid Perps clearinghouse equity & positions for the configured account.
     */
    fun fetchClearinghouseState(): AccountStateSnapshot? {
        val configuredAccount = BuildConfig.HYPERLIQUID_ACCOUNT_ADDRESS.trim()
        val userAddr = if (isValidEthAddress(configuredAccount)) {
            configuredAccount
        } else {
            getWalletStatus().agentAddress
        }
        if (!isValidEthAddress(userAddr)) return null
        return try {
            val body = JSONObject().apply {
                put("type", "clearinghouseState")
                put("user", userAddr)
            }
            val req = Request.Builder()
                .url("${baseUrl()}/info")
                .post(body.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = JSONObject(resp.body?.string() ?: "{}")
                val marginSummary = root.optJSONObject("marginSummary") ?: return null
                val equity = marginSummary.optString("accountValue", "0").toDoubleOrNull() ?: 0.0
                val marginUsed = marginSummary.optString("totalMarginUsed", "0").toDoubleOrNull() ?: 0.0
                val withdrawable = root.optString("withdrawable", "0").toDoubleOrNull() ?: 0.0
                val assetPositions = root.optJSONArray("assetPositions")
                var activeCount = 0
                if (assetPositions != null) {
                    for (i in 0 until assetPositions.length()) {
                        val szi = assetPositions.getJSONObject(i)
                            .optJSONObject("position")
                            ?.optString("szi", "0")
                            ?.toDoubleOrNull() ?: 0.0
                        if (szi != 0.0) activeCount++
                    }
                }
                AccountStateSnapshot(
                    equityUsd = equity,
                    withdrawableUsd = withdrawable,
                    totalMarginUsedUsd = marginUsed,
                    livePositionCount = activeCount
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "clearinghouseState error: ${e.message}")
            null
        }
    }

    /**
     * Fetches open order IDs on Hyperliquid L1 for real Orphan Cleaner reconciliation.
     */
    fun fetchOpenOrderIds(): List<Pair<Int, Long>> {
        val userAddr = BuildConfig.HYPERLIQUID_ACCOUNT_ADDRESS.trim()
        if (!isValidEthAddress(userAddr)) return emptyList()
        return try {
            val body = JSONObject().apply {
                put("type", "openOrders")
                put("user", userAddr)
            }
            val req = Request.Builder()
                .url("${baseUrl()}/info")
                .post(body.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONArray(resp.body?.string() ?: "[]")
                val out = ArrayList<Pair<Int, Long>>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val oid = o.optLong("oid", -1L)
                    if (oid > 0L) out.add(0 to oid)
                }
                out
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Places a cryptographically signed Limit order on Hyperliquid L1 /exchange.
     * - tif = "Alo" (Post-Only) for Grid & Liquidity Absorption
     * - tif = "Ioc" (Immediate-Or-Cancel) for Latency / Impulse
     */
    fun placeLimitOrder(
        meta: HyperliquidAssetMeta,
        isBuy: Boolean,
        price: Double,
        size: Double,
        reduceOnly: Boolean,
        tif: String // "Alo", "Ioc", "Gtc"
    ): ExchangeActionResponse {
        val priceWire = HyperliquidL1Signer.formatPerpPrice(price, meta.szDecimals)
        val sizeWire = HyperliquidL1Signer.formatPerpSize(size, meta.szDecimals)

        val orderMap = linkedMapOf<String, Any?>(
            "a" to meta.assetIndex,
            "b" to isBuy,
            "p" to priceWire,
            "s" to sizeWire,
            "r" to reduceOnly,
            "t" to linkedMapOf<String, Any?>(
                "limit" to linkedMapOf<String, Any?>("tif" to tif)
            )
        )
        val action = linkedMapOf<String, Any?>(
            "type" to "order",
            "orders" to listOf(orderMap),
            "grouping" to "na"
        )
        return postSignedL1Action(action)
    }

    /**
     * Places a cryptographically signed Trigger Stop-Loss or Take-Profit order (reduceOnly = true) on Hyperliquid L1.
     */
    fun placeTriggerOrder(
        meta: HyperliquidAssetMeta,
        isBuy: Boolean,
        triggerPrice: Double,
        executionPrice: Double,
        size: Double,
        tpsl: String, // "sl" or "tp"
        isMarket: Boolean = true
    ): ExchangeActionResponse {
        val execWire = HyperliquidL1Signer.formatPerpPrice(executionPrice, meta.szDecimals)
        val trigWire = HyperliquidL1Signer.formatPerpPrice(triggerPrice, meta.szDecimals)
        val sizeWire = HyperliquidL1Signer.formatPerpSize(size, meta.szDecimals)

        val orderMap = linkedMapOf<String, Any?>(
            "a" to meta.assetIndex,
            "b" to isBuy,
            "p" to execWire,
            "s" to sizeWire,
            "r" to true,
            "t" to linkedMapOf<String, Any?>(
                "trigger" to linkedMapOf<String, Any?>(
                    "isMarket" to isMarket,
                    "triggerPx" to trigWire,
                    "tpsl" to tpsl
                )
            )
        )
        val action = linkedMapOf<String, Any?>(
            "type" to "order",
            "orders" to listOf(orderMap),
            "grouping" to "na"
        )
        return postSignedL1Action(action)
    }

    fun updateLeverage(meta: HyperliquidAssetMeta, leverage: Int, isCross: Boolean = true): ExchangeActionResponse {
        val clamped = leverage.coerceIn(1, meta.maxLeverage)
        val action = linkedMapOf<String, Any?>(
            "type" to "updateLeverage",
            "asset" to meta.assetIndex,
            "isCross" to isCross,
            "leverage" to clamped
        )
        return postSignedL1Action(action)
    }

    fun cancelOrder(assetIndex: Int, oid: Long): ExchangeActionResponse {
        val action = linkedMapOf<String, Any?>(
            "type" to "cancel",
            "cancels" to listOf(
                linkedMapOf<String, Any?>(
                    "a" to assetIndex,
                    "o" to oid
                )
            )
        )
        return postSignedL1Action(action)
    }

    private fun postSignedL1Action(action: LinkedHashMap<String, Any?>): ExchangeActionResponse {
        val privKey = BuildConfig.HYPERLIQUID_API_WALLET_PRIVATE_KEY.trim()
        if (!Secp256k1Signer.isValidPrivateKey(privKey)) {
            return ExchangeActionResponse(
                success = false,
                status = "NO_API_WALLET",
                error = "Configura HYPERLIQUID_API_WALLET_PRIVATE_KEY en Secrets para firma autónoma en L1"
            )
        }
        val vault = BuildConfig.HYPERLIQUID_VAULT_ADDRESS.trim().takeIf { isValidEthAddress(it) }
        val nonce = nextNonce()

        return try {
            val sig = HyperliquidL1Signer.signL1Action(
                privateKeyHex = privKey,
                action = action,
                nonce = nonce,
                isMainnet = isMainnet,
                vaultAddress = vault
            )
            val payload = JSONObject().apply {
                put("action", toJsonValue(action))
                put("nonce", nonce)
                put("signature", JSONObject().apply {
                    put("r", sig.rHex())
                    put("s", sig.sHex())
                    put("v", sig.v)
                })
                if (vault != null) {
                    put("vaultAddress", vault)
                } else {
                    put("vaultAddress", JSONObject.NULL)
                }
            }

            val req = Request.Builder()
                .url("${baseUrl()}/exchange")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return ExchangeActionResponse(false, status = "HTTP_${resp.code}", error = raw.take(180))
                }
                val json = runCatching { JSONObject(raw) }.getOrNull()
                val status = json?.optString("status", "ok") ?: "ok"
                if (status == "err") {
                    return ExchangeActionResponse(false, status = "err", error = json?.optString("response", raw))
                }
                // Extract oid if resting/filled
                val statuses = json?.optJSONObject("response")
                    ?.optJSONObject("data")
                    ?.optJSONArray("statuses")
                val first = statuses?.optJSONObject(0)
                val oid = first?.optJSONObject("resting")?.optLong("oid")
                    ?: first?.optJSONObject("filled")?.optLong("oid")
                val errMsg = first?.optString("error")?.takeIf { it.isNotEmpty() }
                if (errMsg != null) {
                    ExchangeActionResponse(false, status = "rejected", error = errMsg)
                } else {
                    ExchangeActionResponse(true, oid = oid, status = status)
                }
            }
        } catch (e: Exception) {
            ExchangeActionResponse(false, status = "exception", error = e.message)
        }
    }

    private fun toJsonValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply {
            for ((k, v) in value) put(k.toString(), toJsonValue(v))
        }
        is List<*> -> JSONArray().apply {
            for (item in value) put(toJsonValue(item))
        }
        else -> value
    }

    companion object {
        private const val TAG = "HyperliquidClient"
    }
}
