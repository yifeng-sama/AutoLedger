package com.autoledger.data

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * ALDP1 增量差分补丁应用器：
 * 从当前手机已安装的 APK (`applicationInfo.sourceDir`) 复用未变更字节（如 47MB MLKit 模型与 native SO），
 * 结合云端下发的 1~3MB `.patch` 补丁在本地逐字节精确还原完整签名 APK，并通过 SHA-256 严格校验。
 */
object ApkDeltaPatcher {

    private val MAGIC = byteArrayOf('A'.code.toByte(), 'L'.code.toByte(), 'D'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte(), 0)
    private const val OP_EOF = 0
    private const val OP_COPY = 1
    private const val OP_INSERT = 2

    @Volatile
    private var cachedInstalledSha: String? = null

    fun installedApkSha256(context: Context): String {
        cachedInstalledSha?.let { return it }
        return try {
            val sourcePath = context.applicationInfo.sourceDir
            if (sourcePath.isNullOrBlank()) return ""
            val file = File(sourcePath)
            if (!file.exists() || !file.canRead()) return ""
            val sha = sha256OfFile(file)
            cachedInstalledSha = sha
            sha
        } catch (_: Exception) {
            ""
        }
    }

    fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun applyDeltaPatch(
        baseApkFile: File,
        patchFile: File,
        outApkFile: File,
        expectedTargetSha256: String,
        onProgress: (Int) -> Unit = {}
    ): Pair<Boolean, String> {
        if (!baseApkFile.exists() || !baseApkFile.canRead()) {
            return false to "无法读取本地基础安装包"
        }
        if (!patchFile.exists() || !patchFile.canRead()) {
            return false to "增量补丁文件不存在"
        }

        return try {
            val actualBaseSha = sha256OfFile(baseApkFile)
            val outDigest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            var lastPct = -1

            RandomAccessFile(baseApkFile, "r").use { baseRaf ->
                DataInputStream(
                    GZIPInputStream(BufferedInputStream(FileInputStream(patchFile), 64 * 1024))
                ).use { dis ->
                    val magic = ByteArray(MAGIC.size)
                    dis.readFully(magic)
                    if (!magic.contentEquals(MAGIC)) {
                        return false to "增量补丁格式标识无效"
                    }

                    val expectedBaseBytes = ByteArray(32)
                    dis.readFully(expectedBaseBytes)
                    val expectedBaseSha = expectedBaseBytes.joinToString("") { "%02x".format(it) }
                    if (!actualBaseSha.equals(expectedBaseSha, ignoreCase = true)) {
                        return false to "本机安装包哈希与补丁基线不匹配"
                    }

                    val headerTargetBytes = ByteArray(32)
                    dis.readFully(headerTargetBytes)
                    val headerTargetSha = headerTargetBytes.joinToString("") { "%02x".format(it) }
                    if (expectedTargetSha256.length == 64 && !headerTargetSha.equals(expectedTargetSha256, ignoreCase = true)) {
                        return false to "补丁目标版本哈希与元数据不一致"
                    }

                    val targetSize = dis.readLong()
                    if (targetSize <= 0L) {
                        return false to "补丁目标文件大小异常"
                    }

                    val buf = ByteArray(64 * 1024)
                    BufferedOutputStream(FileOutputStream(outApkFile), 64 * 1024).use { out ->
                        loop@ while (true) {
                            when (val op = dis.readUnsignedByte()) {
                                OP_EOF -> break@loop
                                OP_COPY -> {
                                    val offset = dis.readLong()
                                    val length = dis.readInt()
                                    if (offset < 0L || length < 0) {
                                        return false to "补丁 COPY 参数非法"
                                    }
                                    baseRaf.seek(offset)
                                    var rem = length
                                    while (rem > 0) {
                                        val toRead = minOf(buf.size, rem)
                                        baseRaf.readFully(buf, 0, toRead)
                                        out.write(buf, 0, toRead)
                                        outDigest.update(buf, 0, toRead)
                                        rem -= toRead
                                        written += toRead
                                    }
                                }
                                OP_INSERT -> {
                                    val length = dis.readInt()
                                    if (length < 0) {
                                        return false to "补丁 INSERT 长度非法"
                                    }
                                    var rem = length
                                    while (rem > 0) {
                                        val toRead = minOf(buf.size, rem)
                                        dis.readFully(buf, 0, toRead)
                                        out.write(buf, 0, toRead)
                                        outDigest.update(buf, 0, toRead)
                                        rem -= toRead
                                        written += toRead
                                    }
                                }
                                else -> return false to "未知补丁操作码: $op"
                            }
                            val pct = ((written * 100L) / targetSize).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                        out.flush()
                    }

                    val actualTargetSha = outDigest.digest().joinToString("") { "%02x".format(it) }
                    if (written != targetSize || !actualTargetSha.equals(headerTargetSha, ignoreCase = true)) {
                        outApkFile.delete()
                        return false to "补丁合成后 SHA-256 校验失败"
                    }
                    onProgress(100)
                    true to actualTargetSha
                }
            }
        } catch (e: Exception) {
            outApkFile.delete()
            false to (e.message ?: "补丁合成异常")
        }
    }
}
