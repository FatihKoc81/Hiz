package com.hizuyari

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** Hızölçer internet APK channel; Play installations remain managed by Play. */
internal object HizUpdater {
    private const val REPO = "FatihKoc81/Hiz"
    private const val APK = "Hiz-Test.apk"
    private const val MAX_BYTES = 128L * 1024 * 1024
    private val tagPattern = Regex("hiz-test-([1-9][0-9]*)")
    data class Release(val version: Long, val url: String, val size: Long)

    fun parseRelease(text: String): Release? {
        val json = JSONObject(text)
        val tag = json.optString("tag_name")
        val n = tagPattern.matchEntire(tag)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        if (n > Int.MAX_VALUE - 1000L || json.optBoolean("draft") || !json.optBoolean("prerelease")) return null
        val assets = json.optJSONArray("assets") ?: return null
        val list = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }.filter { it.optString("name") == APK }
        if (list.size != 1) return null
        val a = list.single()
        val url = a.optString("browser_download_url")
        val size = a.optLong("size", -1L)
        if (url != "https://github.com/$REPO/releases/download/$tag/$APK" || size !in 1L..MAX_BYTES) return null
        return Release(1000L + n, url, size)
    }

    fun trustedRedirect(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        return u.scheme == "https" && u.port == -1 && u.userInfo == null && u.fragment == null &&
            u.host?.lowercase() in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")
    }

    @Suppress("DEPRECATION")
    private fun code(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun certificates(info: PackageInfo): Set<String> {
        val signs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return signs.orEmpty().map { sign ->
            MessageDigest.getInstance("SHA-256").digest(sign.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        }.toSet()
    }

    fun compatible(installedPackage: String, installedVersion: Long, installedSigners: Set<String>,
                   archivePackage: String, archiveVersion: Long, archiveSigners: Set<String>, expected: Long): Boolean =
        installedPackage == archivePackage && archiveVersion == expected && archiveVersion > installedVersion &&
            installedSigners.isNotEmpty() && installedSigners == archiveSigners

    @Suppress("DEPRECATION")
    fun installedCode(context: Context): Long = code(context.packageManager.getPackageInfo(context.packageName, 0))

    @Suppress("DEPRECATION")
    fun isPlayInstall(context: Context): Boolean {
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            else context.packageManager.getInstallerPackageName(context.packageName)
        }.getOrNull()
        return installer == "com.android.vending"
    }

    fun openPlay(context: Context) {
        val id = context.packageName
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$id")).setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun check(): Release? {
        val c = URL("https://api.github.com/repos/$REPO/releases?per_page=100").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 12_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", "HizAsimi")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            if (c.responseCode !in 200..299) throw IOException("Güncelleme sunucusu: HTTP ${c.responseCode}")
            val releases = org.json.JSONArray(c.inputStream.bufferedReader().use { it.readText() })
            return (0 until releases.length()).mapNotNull { i -> releases.optJSONObject(i)?.let { parseRelease(it.toString()) } }.maxByOrNull { it.version }
                ?: throw IOException("Test APK kaydı doğrulanamadı.")
        } finally { c.disconnect() }
    }

    fun download(context: Context, release: Release, cancelled: () -> Boolean, progress: (Int) -> Unit): File {
        if (isPlayInstall(context) || release.version <= installedCode(context) || release.size !in 1L..MAX_BYTES)
            throw IOException("Geçersiz güncelleme.")
        val tag = "hiz-test-${release.version - 1000L}"
        if (release.url != "https://github.com/$REPO/releases/download/$tag/$APK") throw IOException("Güvenli olmayan APK adresi.")
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "hiz-asimi-${release.version}.apk")
        val partial = File(dir, "hiz-asimi-${release.version}.part.apk")
        partial.delete()
        var url = release.url
        try {
            repeat(5) {
                if (cancelled()) throw CancellationException()
                if (!trustedRedirect(url)) throw IOException("Güvenli olmayan yönlendirme.")
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 15_000
                    c.readTimeout = 60_000
                    c.setRequestProperty("User-Agent", "HizAsimi")
                    val response = c.responseCode
                    if (response in 300..399) {
                        url = URL(URL(url), c.getHeaderField("Location") ?: throw IOException("Yönlendirme eksik.")).toString()
                        return@repeat
                    }
                    if (response !in 200..299) throw IOException("İndirme hatası (HTTP $response)")
                    if (c.contentLengthLong > 0 && c.contentLengthLong != release.size) throw IOException("APK boyutu uyuşmuyor.")
                    var count = 0L
                    var last = -1
                    c.inputStream.use { input ->
                        partial.outputStream().use { output ->
                            val bytes = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelled()) throw CancellationException()
                                val n = input.read(bytes)
                                if (n < 0) break
                                count += n
                                if (count > release.size) throw IOException("APK boyutu aşıldı.")
                                output.write(bytes, 0, n)
                                val percent = (count * 100 / release.size).toInt()
                                if (percent != last) { last = percent; progress(percent) }
                            }
                        }
                    }
                    if (count != release.size || cancelled()) throw IOException("İndirme eksik.")
                    verify(context, partial, release.version)
                    if (out.exists() && !out.delete()) throw IOException("Önceki geçici APK silinemedi.")
                    if (!partial.renameTo(out)) throw IOException("APK kaydedilemedi.")
                    dir.listFiles()?.filter { it != out }?.forEach { it.delete() }
                    return out
                } finally { c.disconnect() }
            }
            throw IOException("Çok fazla yönlendirme.")
        } finally { partial.delete() }
    }

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, expected: Long) {
        val dir = File(context.cacheDir, "updates").canonicalFile
        if (!file.isFile || file.canonicalFile.parentFile != dir || !file.name.endsWith(".apk"))
            throw IOException("Geçersiz APK dosyası.")
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val update = pm.getPackageArchiveInfo(file.path, flags) ?: throw IOException("APK doğrulanamadı.")
        if (!compatible(context.packageName, code(installed), certificates(installed), update.packageName, code(update), certificates(update), expected))
            throw IOException("APK kimliği, sürümü veya imzası eşleşmiyor.")
    }

    fun install(context: Context, file: File, version: Long) {
        if (isPlayInstall(context) || !context.packageManager.canRequestPackageInstalls()) throw IOException("APK kurulum izni yok.")
        verify(context, file, version)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Always open Android's user-facing confirmation; never perform a silent install.
        context.startActivity(intent)
    }
}
