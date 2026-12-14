package com.cfst.app.model

import java.util.Date

/**
 * 测速结果数据类
 */
data class SpeedTestResult(
    val ipAddress: String,          // IP地址
    val packetsSent: Int,           // 发送的包数量
    val packetsReceived: Int,       // 接收的包数量
    val packetLoss: Double,         // 丢包率 (0.00 - 100.00)
    val avgLatency: Double,         // 平均延迟 (ms)
    val downloadSpeed: Double,      // 下载速度 (MB/s)
    val regionCode: String,         // 地区码 (Colo)
    val testTime: Long = System.currentTimeMillis(),  // 测试时间戳
    val dualPortVerified: Boolean = false,           // 是否通过 443 WS + 8443 XHTTP 双端口校验
    val rtt443: Double = 0.0,                        // 443 WS 握手往返延迟 (ms)
    val rtt8443: Double = 0.0,                       // 8443 XHTTP 握手往返延迟 (ms)
    val sourceTag: String = "",                      // 候选来源标记（冷门/云端/追矿/复活/兜底）
    val e2eVerified: Boolean = false,                // 是否已在本地 libxray.so 通过端到端代理验证
    val e2eMbps: Double = 0.0,                       // 本地 E2E 真代理下载速率 (Mbps)
    val e2eTtfbMs: Double = 0.0                      // 本地 E2E 真代理首包 TTFB (ms)
) : Comparable<SpeedTestResult> {

    val speedMbps: Double
        get() = kotlin.math.round(downloadSpeed * 8.0 * 100.0) / 100.0
    
    override fun compareTo(other: SpeedTestResult): Int {
        // 先按丢包率升序，再按延迟升序，最后按下载速度降序
        val lossCompare = this.packetLoss.compareTo(other.packetLoss)
        if (lossCompare != 0) return lossCompare
        
        val latencyCompare = this.avgLatency.compareTo(other.avgLatency)
        if (latencyCompare != 0) return latencyCompare
        
        return other.downloadSpeed.compareTo(this.downloadSpeed)
    }

    fun getTestTimeFormatted(): String {
        val date = Date(this.testTime)
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        return sdf.format(date)
    }
    
    fun toCsvString(): String {
        return "$ipAddress,$packetsSent,$packetsReceived,${String.format("%.2f", packetLoss)},${String.format("%.2f", avgLatency)},${String.format("%.2f", speedMbps)},$regionCode,${getTestTimeFormatted()}"
    }
    
    companion object {
        fun getCsvHeader(): String {
            return "IP 地址,已发送,已接收,丢包率,平均延迟(ms),下载速度(Mbps),地区码,测试时间"
        }
    }
}
