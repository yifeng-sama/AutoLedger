package com.autoledger.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.autoledger.BuildConfig
import com.autoledger.parser.PaymentScreenParser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val available: Boolean,
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val downloadPath: String,
    val patchAvailable: Boolean = false,
    val patchFileName: String = "",
    val patchSizeBytes: Long = 0L,
    val patchSha256: String = "",
    val patchDownloadPath: String = ""
) {
    fun hasNewerVersion(): Boolean = available && versionCode > BuildConfig.VERSION_CODE
    fun formattedSizeMb(): String = String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
    fun formattedPatchSizeMb(): String = String.format(Locale.US, "%.1f MB", patchSizeBytes / (1024.0 * 1024.0))
    fun hasUsablePatch(): Boolean = patchAvailable && patchSizeBytes > 0L && patchDownloadPath.isNotBlank()
    fun preferredDownloadLabel(): String =
        if (hasUsablePatch()) "增量补丁 ${formattedPatchSizeMb()}" else formattedSizeMb()
}

/**
 * 局域网/云端直连 OTA 更新器 & 动态规则热更新：
 * 1) 优先静默拉取服务端热更新规则与 UI 预设 (`rules.json`)，小改动免发包秒生效；
 * 2) 若服务器发布了新版 APK，优先匹配本机 APK 哈希下发仅 1~3MB 的真增量差分补丁并在本地精确还原；
 * 3) 若补丁不可用或本机基线不一致，自动无感降级为全量包下载 + SHA-256 校验覆盖安装。
 */
object AppUpdater {

    private val downloadClient: OkHttpClient by lazy {
        BackendClient.sharedOkHttpClient().newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private fun metaClient(prefs: Prefs): OkHttpClient =
        downloadClient.newBuilder()
            .addInterceptor(TransportCryptoInterceptor(prefs))
            .build()

    private fun resolveActiveBaseUrl(prefs: Prefs): String? {
        val primary = prefs.serverUrl.trim().trimEnd('/')
        if (primary.isNotBlank() && (!BackendClient.isPrivateLanUrl(primary) || LanDiscovery.probeHealth(primary))) {
            return primary
        }
        if (prefs.autoDiscoverLan && BackendClient.isPrivateLanUrl(primary)) {
            val found = runBlocking {
                LanDiscovery.discoverServerUrl(
                    port = 8765,
                    candidateUrls = listOfNotNull(prefs.fallbackServerUrl.takeIf { it.isNotBlank() })
                )
            }
            if (!found.isNullOrBlank()) {
                prefs.serverUrl = found
                return found
            }
        }
        return primary.ifBlank { null }
    }

    fun checkLatestUpdate(prefs: Prefs, context: Context? = null): Pair<AppUpdateInfo?, String?> {
        val base = resolveActiveBaseUrl(prefs) ?: return null to "未配置服务器地址"
        return try {
            val baseSha = context?.let { ApkDeltaPatcher.installedApkSha256(it) }.orEmpty()
            val url = buildString {
                append("$base/api/app-update/latest?base_version_code=${BuildConfig.VERSION_CODE}")
                if (baseSha.length == 64) {
                    append("&base_sha256=$baseSha")
                }
            }
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${prefs.activeBearerToken()}")
                .get()
                .build()
            metaClient(prefs).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null to "HTTP ${resp.code}"
                val o = JSONObject(resp.body?.string().orEmpty())
                val info = AppUpdateInfo(
                    available = o.optBoolean("available", false),
                    versionCode = o.optInt("version_code", 0),
                    versionName = o.optString("version_name", ""),
                    changelog = o.optString("changelog", ""),
                    fileName = o.optString("file_name", "AutoLedger-update.apk"),
                    sizeBytes = o.optLong("size_bytes", 0L),
                    sha256 = o.optString("sha256", "").lowercase(),
                    downloadPath = o.optString("download_path", "/api/app-update/download"),
                    patchAvailable = o.optBoolean("patch_available", false),
                    patchFileName = o.optString("patch_file_name", ""),
                    patchSizeBytes = o.optLong("patch_size_bytes", 0L),
                    patchSha256 = o.optString("patch_sha256", "").lowercase(),
                    patchDownloadPath = o.optString("patch_download_path", "")
                )
                info to null
            }
        } catch (e: Exception) {
            null to (e.message ?: "无法连接服务器")
        }
    }

    /** 静默同步热更新解析规则与 UI 配置预设（无需下载 APK 即刻生效） */
    fun syncHotRules(prefs: Prefs): Int {
        val base = prefs.serverUrl.trim().trimEnd('/')
        if (base.isBlank()) return prefs.hotRulesVersion
        return try {
            val req = Request.Builder()
                .url("$base/api/app-update/rules")
                .header("Authorization", "Bearer ${prefs.activeBearerToken()}")
                .get()
                .build()
            metaClient(prefs).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return prefs.hotRulesVersion
                val raw = resp.body?.string().orEmpty()
                val o = JSONObject(raw)
                val ver = o.optInt("rules_version", 0)
                if (ver > 0) {
                    prefs.hotRulesJson = raw
                    prefs.hotRulesVersion = ver
                    PaymentScreenParser.applyRemoteHotRules(raw)
                    HotConfigStore.applyRemoteRulesJson(raw)
                }
                ver
            }
        } catch (_: Exception) {
            prefs.hotRulesVersion
        }
    }

    private fun buildBinaryRequest(base: String, path: String, prefs: Prefs): Request {
        val url = if (path.startsWith("http")) path else "$base$path"
        val reqBuilder = Request.Builder().url(url).get()
        // 若服务端下发了短效 HMAC 下载票据 (dl_ticket)，绝不在明文流中暴露账号会话令牌
        if (!url.contains("dl_ticket=")) {
            reqBuilder.header("Authorization", "Bearer ${prefs.activeBearerToken()}")
        }
        return reqBuilder.build()
    }

    private fun downloadBinaryToFile(
        base: String,
        path: String,
        expectedSize: Long,
        expectedSha256: String,
        destFile: File,
        prefs: Prefs,
        onRetryFreshPath: () -> String?,
        onProgress: (Int) -> Unit
    ): Pair<Boolean, String?> {
        return try {
            var activePath = path
            var resp = downloadClient.newCall(buildBinaryRequest(base, activePath, prefs)).execute()
            if (resp.code == 426) {
                resp.close()
                val refreshed = onRetryFreshPath()
                if (!refreshed.isNullOrBlank()) {
                    activePath = refreshed
                    resp = downloadClient.newCall(buildBinaryRequest(base, activePath, prefs)).execute()
                } else {
                    return false to "下载失败 HTTP 426（请先点击右上角同步刷新后再试）"
                }
            }
            resp.use { finalResp ->
                if (!finalResp.isSuccessful) return false to "下载失败 HTTP ${finalResp.code}"
                val body = finalResp.body ?: return false to "下载内容为空"
                val total = body.contentLength().takeIf { it > 0L } ?: expectedSize.coerceAtLeast(1L)
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                        output.flush()
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (expectedSha256.length == 64 && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                    destFile.delete()
                    return false to "文件校验失败（SHA-256 不一致），请重试"
                }
                true to null
            }
        } catch (e: IOException) {
            destFile.delete()
            false to "下载中断：${e.message}"
        } catch (e: Exception) {
            destFile.delete()
            false to "下载异常：${e.message}"
        }
    }

    fun downloadAndVerifyApk(
        context: Context,
        prefs: Prefs,
        info: AppUpdateInfo,
        onStageHint: (String) -> Unit = {},
        onProgress: (Int) -> Unit
    ): Pair<File?, String?> {
        val base = resolveActiveBaseUrl(prefs) ?: return null to "未连接服务器"
        // 下载前优先静默换取最新短效票据及增量补丁信息
        val freshInfo = checkLatestUpdate(prefs, context).first?.takeIf {
            it.available && it.versionCode >= info.versionCode && it.downloadPath.isNotBlank()
        } ?: info

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "AutoLedger-update.apk")
        val tmp = File(dir, "AutoLedger-update.apk.part")

        // 优先走真增量差分补丁通道（仅下载几 MB，在手机本地毫秒级合成精确签名 APK）
        if (freshInfo.hasUsablePatch()) {
            val baseApkPath = context.applicationInfo.sourceDir
            val baseApkFile = if (!baseApkPath.isNullOrBlank()) File(baseApkPath) else null
            if (baseApkFile != null && baseApkFile.exists() && baseApkFile.canRead()) {
                val patchTmp = File(dir, "AutoLedger-update.patch.part")
                onStageHint("正在下载增量补丁 (${freshInfo.formattedPatchSizeMb()})...")
                val (pOk, pErr) = downloadBinaryToFile(
                    base = base,
                    path = freshInfo.patchDownloadPath,
                    expectedSize = freshInfo.patchSizeBytes,
                    expectedSha256 = freshInfo.patchSha256,
                    destFile = patchTmp,
                    prefs = prefs,
                    onRetryFreshPath = {
                        checkLatestUpdate(prefs, context).first?.takeIf { it.hasUsablePatch() }?.patchDownloadPath
                    },
                    onProgress = { pct -> onProgress((pct * 80) / 100) }
                )
                if (pOk) {
                    onStageHint("增量补丁已下载，正在本机合成完整安装包...")
                    val (applyOk, applyMsg) = ApkDeltaPatcher.applyDeltaPatch(
                        baseApkFile = baseApkFile,
                        patchFile = patchTmp,
                        outApkFile = tmp,
                        expectedTargetSha256 = freshInfo.sha256,
                        onProgress = { pct -> onProgress(80 + (pct * 19) / 100) }
                    )
                    patchTmp.delete()
                    if (applyOk) {
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                        onProgress(100)
                        CaptureDebugLog.add(
                            "OTA更新",
                            "增量补丁 ${freshInfo.formattedPatchSizeMb()} 合成 v${freshInfo.versionName} 成功，SHA-256 校验通过"
                        )
                        return target to null
                    } else {
                        CaptureDebugLog.add("OTA更新", "增量补丁合成失败($applyMsg)，自动降级全量包")
                    }
                } else {
                    patchTmp.delete()
                    CaptureDebugLog.add("OTA更新", "增量补丁下载失败($pErr)，自动降级全量包")
                }
                onStageHint("增量补丁不适用，已自动切换全量包 (${freshInfo.formattedSizeMb()})...")
                onProgress(0)
            }
        }

        // 全量包兜底下载通道
        onStageHint("正在下载完整安装包 (${freshInfo.formattedSizeMb()})...")
        val (ok, err) = downloadBinaryToFile(
            base = base,
            path = freshInfo.downloadPath,
            expectedSize = freshInfo.sizeBytes,
            expectedSha256 = freshInfo.sha256,
            destFile = tmp,
            prefs = prefs,
            onRetryFreshPath = {
                checkLatestUpdate(prefs, context).first?.takeIf { it.available && it.downloadPath.isNotBlank() }?.downloadPath
            },
            onProgress = onProgress
        )
        if (!ok) {
            return null to (err ?: "下载失败")
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        onProgress(100)
        CaptureDebugLog.add("OTA更新", "已从服务器下载 v${freshInfo.versionName} (${freshInfo.formattedSizeMb()})，SHA-256 校验通过")
        return target to null
    }

    /** 唤起 Android 系统安装器原地覆盖更新（保留所有权限）；若首次未开未知来源安装权限则自动引导一步 */
    fun launchSystemInstall(context: Context, apkFile: File): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return false to "请先开启「允许来自此来源的应用」开关，开启后返回再点安装"
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        return true to "已唤起系统覆盖更新界面"
    }

    /** Root 设备可选：真正一键静默原地覆盖安装（无需点系统确认框，保留所有权限） */
    fun installViaRootSilent(apkFile: File): Pair<Boolean, String> {
        return try {
            val tmpRemote = "/data/local/tmp/autoledger_ota.apk"
            val cmd = "cp '${apkFile.absolutePath}' '$tmpRemote' && pm install -r '$tmpRemote' && rm -f '$tmpRemote'"
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            val code = p.waitFor()
            if (code == 0 || out.contains("Success", ignoreCase = true)) {
                true to "Root 静默覆盖更新成功"
            } else {
                false to "Root 安装未成功(${out.take(80)})，将改为系统安装器"
            }
        } catch (e: Exception) {
            false to "Root 静默安装不可用：${e.message}"
        }
    }
}
