package cn.liuguang.nativeapp

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

private const val DOWNLOAD = "https://$HOST:8443/download/"
private const val MAX_APK = 100L * 1024 * 1024

internal fun versionParts(version: String): List<Int> {
    require(Regex("""(0|[1-9][0-9]{0,5})(\.(0|[1-9][0-9]{0,5})){2}""").matches(version))
    return version.split('.').map { it.toInt() }
}

internal fun newer(candidate: String, installed: String = BuildConfig.VERSION_NAME): Boolean {
    val a = versionParts(candidate)
    val b = versionParts(installed)
    val index = a.indices.firstOrNull { a[it] != b[it] } ?: return false
    return a[index] > b[index]
}

@Suppress("DEPRECATION")
private fun signingKeys(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28)
    info.signingInfo?.apkContentsSigners.orEmpty().toSet() else info.signatures.orEmpty().toSet()

@Suppress("DEPRECATION")
internal fun verifyUpdate(context: Context, apk: File, expected: String) {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val installed = pm.getPackageInfo(context.packageName, flags)
    val candidate = requireNotNull(pm.getPackageArchiveInfo(apk.absolutePath, flags))
    checkUpgrade(installed, candidate, expected)
}

internal fun checkUpgrade(installed: PackageInfo, candidate: PackageInfo, expected: String) {
    require(candidate.packageName == installed.packageName)
    val trusted = signingKeys(installed)
    require(trusted.isNotEmpty() && trusted == signingKeys(candidate))
    require(candidate.versionName == expected && newer(expected, requireNotNull(installed.versionName)))
    require(PackageInfoCompat.getLongVersionCode(candidate) > PackageInfoCompat.getLongVersionCode(installed))
}

internal class NativeUpdate(private val client: OkHttpClient = LumoApi().client) {
    suspend fun latest() = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(DOWNLOAD + "native-version.txt").header("Cache-Control", "no-cache").build()
        client.newCall(request).execute().use { response ->
            check(response.code == 200)
            val body = requireNotNull(response.body)
            require(!body.source().request(128))
            body.string().trim().also { versionParts(it) }
        }
    }

    suspend fun download(context: Context, version: String, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        require(newer(version))
        val dir = context.cacheDir.resolve("native-updates").apply { mkdirs() }
        val output = File.createTempFile("liuguang-$version-", ".apk", dir)
        val request = Request.Builder().url(DOWNLOAD + "liuguang-native-$version-debug.apk").build()
        try {
            client.newBuilder().callTimeout(180, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                check(response.code == 200)
                val body = requireNotNull(response.body)
                val size = body.contentLength()
                require(size <= MAX_APK)
                val input = body.byteStream()
                output.outputStream().use { file ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val bytes = input.read(buffer)
                        if (bytes < 0) break
                        total += bytes
                        require(total <= MAX_APK)
                        file.write(buffer, 0, bytes)
                        if (size > 0) progress(total.toFloat() / size)
                    }
                    require(total > 0 && (size < 0 || total == size))
                }
            }
            ensureActive()
            verifyUpdate(context, output, version)
            output
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }
}

internal fun installer(context: Context, file: File): Intent {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".camera", file)
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
