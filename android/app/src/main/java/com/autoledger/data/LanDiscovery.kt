package com.autoledger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

object LanDiscovery {

    private val fastClient = OkHttpClient.Builder()
        .connectTimeout(600, TimeUnit.MILLISECONDS)
        .readTimeout(900, TimeUnit.MILLISECONDS)
        .build()

    fun probeHealth(baseUrl: String): Boolean {
        val normalized = baseUrl.trim().trimEnd('/')
        if (normalized.isBlank()) return false
        return try {
            val req = Request.Builder().url("$normalized/health").get().build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                json.optBoolean("ok", false) && json.optString("service") == "auto-ledger"
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 获取当前手机 Wi-Fi 所在的私网 IPv4 地址，用于扫描同局域网 /24 网段的 Docker 后端。
     */
    fun getLocalIpv4Addresses(): List<String> {
        val result = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.contains("rmnet") || name.contains("ccmni") || name.contains("dummy")) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("10.") || ip.startsWith("192.168.") || ip.startsWith("172.")) {
                            result.add(ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.distinct()
    }

    /**
     * 自动发现局域网内的 AutoLedger Docker 服务：
     * 1. 优先探测配置的备用地址（如 mDNS 固定域名 http://your-host.local:8765）
     * 2. 若未命中，并发扫描当前 Wi-Fi 的 /24 网段（约 1~2 秒完成）
     */
    suspend fun discoverServerUrl(
        port: Int = 8765,
        candidateUrls: List<String> = emptyList()
    ): String? = coroutineScope {
        // 1. 先查候选固定地址（mDNS .local 等）
        for (url in candidateUrls.distinct()) {
            val clean = url.trim().trimEnd('/')
            if (clean.isNotBlank() && probeHealth(clean)) {
                CaptureDebugLog.add("寻址", "候选地址命中：$clean")
                return@coroutineScope clean
            }
        }

        // 2. 并发扫描当前 Wi-Fi 所在 /24 网段
        val localIps = getLocalIpv4Addresses()
        if (localIps.isEmpty()) {
            CaptureDebugLog.add("寻址", "未检测到有效 Wi-Fi 局域网 IP")
            return@coroutineScope null
        }

        val sem = Semaphore(48)
        for (myIp in localIps) {
            val parts = myIp.split(".")
            if (parts.size != 4) continue
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
            CaptureDebugLog.add("寻址", "正在扫描网段 $prefix.1~254:$port ...")

            val jobs = (1..254).map { lastOctet ->
                async(Dispatchers.IO) {
                    val target = "http://$prefix.$lastOctet:$port"
                    sem.withPermit {
                        if (probeHealth(target)) target else null
                    }
                }
            }
            val found = jobs.awaitAll().firstOrNull { it != null }
            if (found != null) {
                CaptureDebugLog.add("寻址", "局域网自动发现 Docker：$found")
                return@coroutineScope found
            }
        }
        CaptureDebugLog.add("寻址", "局域网未发现运行在 :$port 的 AutoLedger")
        null
    }
}
