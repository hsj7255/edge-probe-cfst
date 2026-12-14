package com.cfst.app.speedtest

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.round

object CloudflareTrace {
    private const val TRACE_URL = "http://speed.cloudflare.com/cdn-cgi/trace"
    private const val HOST_NAME = "speed.cloudflare.com"
    private val DE_COLOS = setOf("FRA", "AMS", "LHR", "CDG", "MAD", "MXP", "ZRH", "WAW", "ARN", "VIE")
    private val coloRegex = Regex("""(?m)^colo=([A-Z0-9]+)""")

    data class ZeroLossResult(
        val ip: String,
        val ok: Boolean,
        val tries: Int,
        val avgRttMs: Double = 0.0,
        val colo: String = "",
        val region: String = "DE",
        val reason: String = "ok"
    )

    internal fun parseColoFromTrace(body: String): String {
        val match = coloRegex.find(body)
        if (match != null) return match.groupValues[1].uppercase(Locale.US)
        for (line in body.lines()) {
            if (line.lowercase(Locale.US).contains("cf-ray:")) {
                val tail = line.substringAfterLast("-").trim().uppercase(Locale.US)
                if (tail.isNotEmpty()) return tail
            }
        }
        return "N/A"
    }

    fun coloToRegion(colo: String?): String {
        val c = colo?.trim()?.uppercase(Locale.US).orEmpty()
        return if (c in DE_COLOS) "DE" else "US"
    }

    /**
     * 对齐 PC 端 _probe_cf_zero_loss：连续 tries 次 TLS 443 trace 全通（0% 丢包）才判存活
     */
    fun probeZeroLoss(
        ip: String,
        sslFactory: SSLSocketFactory,
        tries: Int = 2,
        timeoutMs: Int = 1800
    ): ZeroLossResult {
        val safeTries = tries.coerceAtLeast(1)
        val rtts = mutableListOf<Double>()
        var colo = ""
        for (attempt in 0 until safeTries) {
            try {
                val t0 = System.nanoTime()
                Socket().use { raw ->
                    raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
                    raw.soTimeout = timeoutMs
                    (sslFactory.createSocket(raw, HOST_NAME, 443, true) as SSLSocket).use { ssl ->
                        val params = ssl.sslParameters
                        params.serverNames = listOf(SNIHostName(HOST_NAME))
                        ssl.sslParameters = params
                        ssl.startHandshake()
                        val req = "GET /cdn-cgi/trace HTTP/1.1\r\nHost: $HOST_NAME\r\nConnection: close\r\n\r\n"
                        ssl.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
                        ssl.outputStream.flush()
                        val buf = ByteArray(1024)
                        val n = ssl.inputStream.read(buf)
                        if (n <= 0) {
                            return ZeroLossResult(ip = ip, ok = false, tries = safeTries, reason = "empty_trace")
                        }
                        val resp = String(buf, 0, n, StandardCharsets.UTF_8)
                        rtts.add((System.nanoTime() - t0) / 1_000_000.0)
                        if (colo.isEmpty()) {
                            val parsed = parseColoFromTrace(resp)
                            if (parsed != "N/A") colo = parsed
                        }
                    }
                }
            } catch (_: java.net.SocketTimeoutException) {
                return ZeroLossResult(ip = ip, ok = false, tries = safeTries, reason = "timeout")
            } catch (_: java.net.ConnectException) {
                return ZeroLossResult(ip = ip, ok = false, tries = safeTries, reason = "refused")
            } catch (_: javax.net.ssl.SSLException) {
                return ZeroLossResult(ip = ip, ok = false, tries = safeTries, reason = "ssl_err")
            } catch (e: Exception) {
                return ZeroLossResult(ip = ip, ok = false, tries = safeTries, reason = "net_${e.javaClass.simpleName}")
            }
        }
        val avgRtt = round((rtts.sum() / rtts.size) * 10.0) / 10.0
        val region = if (colo.isNotEmpty()) coloToRegion(colo) else "DE"
        return ZeroLossResult(
            ip = ip,
            ok = true,
            tries = safeTries,
            avgRttMs = avgRtt,
            colo = colo.ifEmpty { region },
            region = region,
            reason = "ok"
        )
    }

    private val sharedConnectionPool = ConnectionPool(10, 2, TimeUnit.MINUTES)
    private val baseClient = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    suspend fun getRegionCode(ip: String): String = withContext(Dispatchers.IO) {
        try {
            val client = baseClient.newBuilder()
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (hostname == HOST_NAME) {
                            return try {
                                listOf(InetAddress.getByName(ip))
                            } catch (e: Exception) {
                                emptyList()
                            }
                        }
                        return Dns.SYSTEM.lookup(hostname)
                    }
                })
                .build()

            val request = Request.Builder()
                .url(TRACE_URL)
                .header("Host", HOST_NAME)
                .header("User-Agent", "Mozilla/5.0")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext "N/A"

                val body = response.body?.string().orEmpty()
                val coloRegex = Regex("""(?m)^colo=([A-Z0-9]+)""")
                val match = coloRegex.find(body)
                match?.groupValues?.get(1) ?: "N/A"
            }
        } catch (e: Exception) {
            "N/A"
        }
    }
}
