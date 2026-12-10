package com.openzeekr.app

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.openzeekr.app.net.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class AppUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val digest = inputData.getString("digest") ?: return@withContext Result.failure()
        val url = inputData.getString("url") ?: return@withContext Result.failure()
        val version = inputData.getString("version") ?: return@withContext Result.failure()
        val size = inputData.getLong("size", 0)
        val ctx = applicationContext
        val target = file(ctx, digest)
        val partial = File(target.parentFile, "$id.part.apk")
        try {
            target.parentFile?.mkdirs()
            val hash = MessageDigest.getInstance("SHA-256")
            val call = http.newCall(Request.Builder().url(url).build())
            call.execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) throw IOException("Download failed")
                body.byteStream().use { source ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        var progress = -1
                        while (true) {
                            ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > size) return@withContext mismatch()
                            hash.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            val percent = (total * 100 / size).toInt()
                            if (percent != progress) {
                                progress = percent
                                setProgress(workDataOf("percent" to percent))
                            }
                        }
                        if (total != size) throw IOException("Incomplete download")
                    }
                }
            }
            val expected = digest.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            if (!MessageDigest.isEqual(expected, hash.digest()) || !isUpgrade(ctx, partial, version)) {
                return@withContext mismatch()
            }
            if (!partial.renameTo(target)) throw IOException("Cannot save update")
            Result.success()
        } catch (_: IOException) {
            Result.failure()
        } finally {
            partial.delete()
        }
    }

    private fun mismatch() = Result.failure(workDataOf("mismatch" to true))

    companion object {
        private val http = OkHttpClient.Builder().followSslRedirects(false).build()

        fun workName(digest: String) = "zeekrmate-update-$digest"

        fun file(context: Context, digest: String) = File(context.cacheDir, "app-updates/$digest.apk")

        fun enqueue(context: Context, release: ReleaseInfo) {
            val apk = release.apk ?: return
            val work = OneTimeWorkRequestBuilder<AppUpdateWorker>().setInputData(workDataOf(
                "url" to apk.url, "digest" to apk.sha256, "size" to apk.size, "version" to release.version,
            )).build()
            WorkManager.getInstance(context).enqueueUniqueWork(workName(apk.sha256), ExistingWorkPolicy.KEEP, work)
        }

        @Suppress("DEPRECATION")
        private fun isUpgrade(context: Context, file: File, version: String): Boolean {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val next = pm.getPackageArchiveInfo(file.path, flags) ?: return false
            val installed = pm.getPackageInfo(context.packageName, flags)
            fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners?.toSet() else signatures?.toSet()
            fun PackageInfo.code() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
            val signers = installed.signers()
            return next.packageName == context.packageName && next.versionName == version &&
                next.code() > installed.code() && !signers.isNullOrEmpty() && next.signers() == signers
        }
    }
}
