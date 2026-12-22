package com.openzeekr.app

import android.content.Context
import android.content.pm.PackageInfo
import androidx.core.content.pm.PackageInfoCompat.getLongVersionCode
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.openzeekr.app.net.ReleaseApk
import com.openzeekr.app.net.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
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
        if (!sha256.matches(digest) || size <= 0) return@withContext mismatch()
        val target = file(ctx, digest)
        val partial = File(target.parentFile, "$id.part.apk")
        try {
            target.parentFile?.mkdirs()
            val hash = MessageDigest.getInstance("SHA-256")
            val call = http.newCall(Request.Builder().url(url).build())
            // A blocked read does not see coroutine cancellation until the socket is closed.
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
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
            } finally {
                cancellation.cancel()
            }
            ensureActive()
            val expected = digest.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            if (!MessageDigest.isEqual(expected, hash.digest()) || !isUpgrade(ctx, partial, version)) {
                return@withContext mismatch()
            }
            if (publish(ctx, partial, target)) Result.success() else Result.failure()
        } catch (_: IOException) {
            ensureActive()
            Result.failure()
        } finally {
            partial.delete()
        }
    }

    private fun mismatch() = Result.failure(workDataOf("mismatch" to true))

    companion object {
        private val sha256 = Regex("[a-f0-9]{64}")
        private val http = OkHttpClient.Builder().followSslRedirects(false).build()

        fun workName(digest: String) = "zeekrmate-update-$digest"

        fun file(context: Context, digest: String) = File(context.cacheDir, "app-updates/$digest.apk")

        /** Job history can be pruned independently of the verified APK in our private cache. */
        internal suspend fun verifiedDownload(context: Context, apk: ReleaseApk, version: String): File? =
            withContext(Dispatchers.IO) {
                if (!sha256.matches(apk.sha256)) return@withContext null
                val cached = file(context, apk.sha256)
                if (!cached.isFile || cached.length() != apk.size) return@withContext null
                try {
                    val hash = MessageDigest.getInstance("SHA-256")
                    cached.inputStream().buffered().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            hash.update(buffer, 0, count)
                        }
                    }
                    val expected = apk.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                    cached.takeIf { MessageDigest.isEqual(hash.digest(), expected) && isUpgrade(context, it, version) }
                } catch (_: IOException) {
                    null
                }
            }

        @Synchronized
        private fun publish(context: Context, partial: File, target: File): Boolean {
            if (!partial.renameTo(target)) throw IOException("Cannot save update")
            pruneDownloads(context, target)
            return target.isFile
        }

        // A worker per digest can finish out of order. Keep the newest installable version
        // and leave partial files to their owners, including while the app starts up.
        @Synchronized
        internal fun pruneDownloads(context: Context, preferred: File? = null) {
            val downloads = File(context.cacheDir, "app-updates").listFiles { file ->
                file.isFile && file.extension == "apk" && sha256.matches(file.nameWithoutExtension)
            } ?: return
            if (downloads.isEmpty()) return
            val pm = context.packageManager
            val installed = getLongVersionCode(pm.getPackageInfo(context.packageName, 0))
            val versions = downloads.mapNotNull { file ->
                val archive = pm.getPackageArchiveInfo(file.path, 0)
                if (archive?.packageName == context.packageName) file to getLongVersionCode(archive)
                else {
                    file.delete()
                    null
                }
            }
            val newest = versions.maxOfOrNull { it.second } ?: return
            val keep = if (newest > installed) {
                val candidates = versions.filter { it.second == newest }
                candidates.firstOrNull { it.first == preferred } ?: candidates.minBy { it.first.name }
            } else null
            for (download in versions) {
                if (download != keep) download.first.delete()
            }
        }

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
            val signers = installed.signers()
            return next.packageName == context.packageName && next.versionName == version &&
                getLongVersionCode(next) > getLongVersionCode(installed) && !signers.isNullOrEmpty() && next.signers() == signers
        }
    }
}
