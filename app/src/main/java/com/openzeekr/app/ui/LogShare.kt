package com.openzeekr.app.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.openzeekr.app.R
import com.openzeekr.app.util.LogCrypto
import com.openzeekr.app.util.Logx
import java.io.File

/**
 * Encrypt the current log and hand it to the system share sheet as a FILE, so a non-technical
 * tester can email/attach it. The file is written under cacheDir/exports/ (the path the app's
 * FileProvider already exposes) and shared read-only via a content:// URI. Unlike a clipboard copy
 * this has no length cap, so long logs stay intact (and therefore decryptable). Returns a short
 * status string for the UI. Shares NOTHING on any crypto/IO failure - never the plaintext log.
 *
 * Used from Settings (LogViewer) and from onboarding's login step, so a tester who can't reach
 * Settings (login fails before the app opens) can still send us a diagnostic log.
 */
suspend fun shareEncryptedLog(ctx: Context): String {
    return try {
        val chooser = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val blob = LogCrypto.encryptToBase64(diagnosticLog(ctx))
                ?: return@withContext null
            val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
            val cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(1)
            dir.listFiles()?.filter { it.isFile && it.name.startsWith("zeekrmate-log-") &&
                it.extension == "txt" && it.lastModified() in 1L until cutoff }?.forEach { it.delete() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val file = File.createTempFile("zeekrmate-log-$stamp-", ".txt", dir).apply { writeText(blob) }
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, ctx.getString(R.string.logshare_email_subject, stamp))
                putExtra(Intent.EXTRA_TEXT, ctx.getString(R.string.logshare_email_body))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, ctx.getString(R.string.logshare_chooser_title))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)  // launched from a non-Activity context
        } ?: return ctx.getString(R.string.logshare_failed_nothing)
        ctx.startActivity(chooser)
        ctx.getString(R.string.logshare_ready)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        ctx.getString(R.string.logshare_failed_reason, error.message ?: "")
    }
}


internal fun diagnosticLog(context: android.content.Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val code = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
    return "ZeekrMate ${info.versionName} (build $code)\n" + Logx.dump()
}
