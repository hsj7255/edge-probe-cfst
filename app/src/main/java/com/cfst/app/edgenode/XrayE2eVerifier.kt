package com.cfst.app.edgenode

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.round

/**
 * 基于随 APK 打包的 libxray.so (Xray-core arm64-v8a) 在端内起隔离 SOCKS5 端口，
 * 对候选 IPv4/IPv6 执行真代理链路 (VLESS+TLS+uTLS Chrome+ECH+WS) E2E 门禁与自适应下载测速。
 */
class XrayE2eVerifier(
    private val context: Context,
    private val proxyUuid: String,
    private val deDomain: String,
    private val usDomain: String,
    private val wsPath: String
) : EdgeNodeReporter.E2eProxyVerifier {

    override suspend fun verifyViaLocalProxy(
        ip: String,
        region: String,
        timeoutMs: Int
    ): EdgeNodeReporter.E2eVerificationResult = withContext(Dispatchers.IO) {
        if (proxyUuid.isBlank()) {
            return@withContext EdgeNodeReporter.E2eVerificationResult(
                verified = false,
                note = "edge_only: missing proxy_uuid (sync /candidates or import config)"
            )
        }
        val xrayBin = resolveXrayBinary(context)
            ?: return@withContext EdgeNodeReporter.E2eVerificationResult(
                verified = false,
                note = "edge_only: libxray.so unavailable on this device ABI"
            )

        val regUpper = if (region.equals("US", ignoreCase = true)) "US" else "DE"
        val sni = (if (regUpper == "DE") deDomain else usDomain).ifBlank { deDomain.ifBlank { usDomain } }
        if (sni.isBlank()) {
            return@withContext EdgeNodeReporter.E2eVerificationResult(
                verified = false,
                note = "edge_only: missing de_domain/us_domain"
            )
        }

        val port = allocateFreePort()
        val cfgFile = File.createTempFile("xray_e2e_", ".json", context.cacheDir)
        var proc: Process? = null
        try {
            cfgFile.writeText(buildXrayClientConfigJson(port, ip.trim(), sni, wsPath, proxyUuid))
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", cfgFile.absolutePath)
            pb.environment()["GOMEMLIMIT"] = "64MiB"
            pb.environment()["GOGC"] = "40"
            pb.redirectErrorStream(true)
            proc = pb.start()

            if (!waitSocksReady(port, proc, maxWaitMs = 2500L)) {
                return@withContext EdgeNodeReporter.E2eVerificationResult(
                    verified = false,
                    note = "xray_start_timeout"
                )
            }

            measureDownloadViaSocks(port, timeoutMs.coerceAtLeast(4500))
        } catch (e: Exception) {
            EdgeNodeReporter.E2eVerificationResult(
                verified = false,
                note = "e2e_err:${e.javaClass.simpleName}"
            )
        } finally {
            try {
                proc?.destroyForcibly()
            } catch (_: Exception) {
            }
            try {
                cfgFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun measureDownloadViaSocks(port: Int, timeoutMs: Int): EdgeNodeReporter.E2eVerificationResult {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout((timeoutMs + 4500).toLong(), TimeUnit.MILLISECONDS)
            .build()

        val req = Request.Builder()
            .url("https://speed.cloudflare.com/__down?bytes=2000000")
            .header("User-Agent", "EdgeProbe-E2E/2.4")
            .build()

        val tStart = System.nanoTime()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                return EdgeNodeReporter.E2eVerificationResult(verified = false, note = "http_${resp.code}")
            }
            val body = resp.body ?: return EdgeNodeReporter.E2eVerificationResult(verified = false, note = "empty_body")
            val stream = body.byteStream()
            val buf = ByteArray(16384)
            var tFirstByte = 0L
            var totalBytes = 0L
            val maxStreamWindowNs = 3_500_000_000L

            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                val now = System.nanoTime()
                if (tFirstByte == 0L) tFirstByte = now
                totalBytes += n
                if (now - tFirstByte >= maxStreamWindowNs) break
            }

            if (tFirstByte == 0L || totalBytes < 65_536L) {
                return EdgeNodeReporter.E2eVerificationResult(verified = false, note = "gate_64kb_fail")
            }
            val ttfbMs = round(((tFirstByte - tStart) / 1_000_000.0) * 10.0) / 10.0
            val dlSec = max(0.35, (System.nanoTime() - tFirstByte) / 1_000_000_000.0)
            val mbps = round(((totalBytes * 8.0) / (dlSec * 1_000_000.0)) * 100.0) / 100.0
            if (ttfbMs > 4500.0 || mbps <= 0.0) {
                return EdgeNodeReporter.E2eVerificationResult(verified = false, e2eMbps = mbps, e2eTtfbMs = ttfbMs, note = "ttfb_or_speed_fail")
            }
            return EdgeNodeReporter.E2eVerificationResult(
                verified = true,
                e2eMbps = mbps,
                e2eTtfbMs = ttfbMs,
                note = "xray_e2e_ok"
            )
        }
    }

    private fun allocateFreePort(): Int {
        return ServerSocket(0).use { it.localPort }
    }

    private fun waitSocksReady(port: Int, proc: Process, maxWaitMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 150)
                    return true
                }
            } catch (_: Exception) {
                Thread.sleep(60)
            }
        }
        return false
    }

    companion object {
        fun resolveXrayBinary(context: Context): File? {
            val f = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
            return if (f.exists() && f.canExecute()) f else null
        }

        fun buildXrayClientConfigJson(
            socksPort: Int,
            targetIp: String,
            sniDomain: String,
            wsPath: String,
            proxyUuid: String
        ): String {
            val cleanIp = targetIp.trim().removePrefix("[").removeSuffix("]")
            val cleanWs = wsPath.trim().ifEmpty { "/ws" }
            val cfg = JSONObject()
            cfg.put("log", JSONObject().put("loglevel", "none"))
            cfg.put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("listen", "127.0.0.1")
                        .put("port", socksPort)
                        .put("protocol", "socks")
                        .put("settings", JSONObject().put("udp", false))
                )
            )
            val outbound = JSONObject()
                .put("tag", "proxy")
                .put("protocol", "vless")
                .put(
                    "settings",
                    JSONObject().put(
                        "vnext",
                        JSONArray().put(
                            JSONObject()
                                .put("address", cleanIp)
                                .put("port", 443)
                                .put(
                                    "users",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", proxyUuid.trim())
                                            .put("encryption", "none")
                                    )
                                )
                        )
                    )
                )
                .put(
                    "streamSettings",
                    JSONObject()
                        .put("network", "ws")
                        .put("security", "tls")
                        .put(
                            "tlsSettings",
                            JSONObject()
                                .put("serverName", sniDomain.trim())
                                .put("allowInsecure", false)
                                .put("fingerprint", "chrome")
                                .put("alpn", JSONArray().put("http/1.1"))
                                .put("echConfigList", "cloudflare-ech.com+https://dns.alidns.com/dns-query")
                        )
                        .put(
                            "wsSettings",
                            JSONObject()
                                .put("path", cleanWs)
                                .put("headers", JSONObject().put("Host", sniDomain.trim()))
                        )
                )
            cfg.put("outbounds", JSONArray().put(outbound))
            return cfg.toString()
        }
    }
}
