package com.umbra.hooks.update

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import com.umbra.hooks.core.ApkDigest
import java.io.File
import java.io.FileInputStream

/**
 * Called only by Umbra's authenticated, serialized update coordinator.
 *
 * No update is enqueued without a release digest, and no downloaded file is
 * reported ready to install until its digest matches and (API 28+) its
 * signing certificates match the installed app's. A fresh download is also
 * verified when DownloadManager reports completion, best effort: if Umbra's
 * process is gone by then, or the user taps the notification first, the
 * system installer's own signer check is the remaining gate.
 */
internal object UpdateDownload {
    private const val PREFS = "umbra_downloads"

    // Single watched download, mirroring the single-entry prefs record.
    @Volatile private var watchedId = -1L
    @Volatile private var watchedTag: String? = null
    @Volatile private var watchedDigest: String? = null
    @Volatile private var receiverRegistered = false

    @Synchronized fun enqueue(context: Context, update: AppUpdate): String {
        val name = UpdateRules.apkName(update.tag)
        val url = UpdateRules.downloadUrl(update.tag, name, update.downloadUrl.orEmpty())
            ?: return "release_unavailable"
        // Fail closed: never enqueue an update we cannot verify afterwards.
        val expected = UpdateRules.validDigest(update.sha256)
            ?: return "digest_unavailable"
        // Legacy public storage needs permissions we deliberately do not request.
        if (Build.VERSION.SDK_INT < 29) return "browser_required"
        return runCatching {
            val manager = context.getSystemService(DownloadManager::class.java)
                ?: return "download_unavailable"
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val id = prefs.getLong(update.tag, -1L)
            if (id >= 0) {
                if (prefs.getString(update.tag + "_sha256", null) != expected) {
                    // Downloaded, or still downloading, under a different
                    // expectation than this release's digest: not usable.
                    manager.remove(id)
                } else {
                    val existing = manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        else null
                    }
                    if (existing == DownloadManager.STATUS_PENDING || existing == DownloadManager.STATUS_RUNNING ||
                        existing == DownloadManager.STATUS_PAUSED) {
                        watchCompletion(context, id, update.tag, expected)
                        return "download_exists"
                    }
                    if (existing == DownloadManager.STATUS_SUCCESSFUL &&
                        manager.getUriForDownloadedFile(id) != null) {
                        // Verify the finished file before telling the user it
                        // is ready to install.
                        when (verify(context, manager, id, expected)) {
                            UpdateRules.DownloadVerdict.ACCEPT -> return "download_exists"
                            UpdateRules.DownloadVerdict.REJECT -> {
                                // Authentic bytes, wrong signer: downloading
                                // again cannot help, so do not loop.
                                manager.remove(id)
                                prefs.edit().clear().apply()
                                unwatch(context, id)
                                return "signer_mismatch"
                            }
                            // Wrong or unreadable bytes: drop and re-download.
                            UpdateRules.DownloadVerdict.REDOWNLOAD -> manager.remove(id)
                        }
                    }
                }
            }
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setDescription("Umbra update")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            val downloadId = manager.enqueue(request)
            prefs.edit().clear().putLong(update.tag, downloadId)
                .putString(update.tag + "_sha256", expected).apply()
            watchCompletion(context, downloadId, update.tag, expected)
            "download_started"
        }.getOrDefault("download_failed")
    }

    /**
     * Copies the download into Umbra's cache (the public Downloads path is
     * not reliably readable under scoped storage) and verifies digest and
     * signer on the copy. Serialized with [enqueue] so the shared temp file
     * and prefs record stay consistent.
     */
    @Synchronized private fun verify(context: Context, manager: DownloadManager,
                                     id: Long, expected: String): UpdateRules.DownloadVerdict {
        val temp = File(context.cacheDir, "umbra-update-verify.apk")
        return try {
            manager.openDownloadedFile(id).use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                }
            }
            val actual = ApkDigest.sha256(temp)
            // Archive signer parsing is reliable from API 28; below that the
            // digest is enforced and the installer checks the signer.
            val signerRequired = Build.VERSION.SDK_INT >= 28
            val signerMatches = if (signerRequired && UpdateRules.digestEquals(expected, actual))
                UpdateSigner.matchesInstalled(context, temp) else null
            UpdateRules.verdict(expected, actual, signerMatches, signerRequired)
        } catch (_: Exception) {
            // Unreadable file: never accept; caller may re-download.
            UpdateRules.DownloadVerdict.REDOWNLOAD
        } finally {
            runCatching { temp.delete() }
        }
    }

    @Synchronized private fun watchCompletion(context: Context, id: Long, tag: String, expected: String) {
        watchedId = id
        watchedTag = tag
        watchedDigest = expected
        if (receiverRegistered) return
        runCatching {
            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            // The sender is the download provider, a different uid, so the
            // receiver must be exported on API 33+. The action is a protected
            // broadcast, and the receiver only ever verifies and possibly
            // removes our own watched download.
            if (Build.VERSION.SDK_INT >= 33) {
                context.applicationContext.registerReceiver(
                    completionReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.applicationContext.registerReceiver(completionReceiver, filter)
            }
            receiverRegistered = true
        }.onFailure { Log.w("UMBRA-UPDATE", "Download completion watch unavailable", it) }
    }

    @Synchronized private fun unwatch(context: Context, id: Long) {
        if (watchedId != id) return
        watchedId = -1L
        watchedTag = null
        watchedDigest = null
        if (receiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(completionReceiver) }
            receiverRegistered = false
        }
    }

    private val completionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id < 0 || id != UpdateDownload.watchedId) return
            val tag = UpdateDownload.watchedTag ?: return
            val expected = UpdateDownload.watchedDigest ?: return
            val appContext = context.applicationContext
            val pending = goAsync()
            Thread({
                try {
                    val manager = appContext.getSystemService(DownloadManager::class.java)
                    if (manager != null &&
                        UpdateDownload.verify(appContext, manager, id, expected) !=
                            UpdateRules.DownloadVerdict.ACCEPT) {
                        // Remove the unverified file so its completion
                        // notification cannot be used to install it. No
                        // automatic retry: the user can request the update
                        // again or use the release page.
                        runCatching { manager.remove(id) }
                        val prefs = appContext.getSharedPreferences(
                            UpdateDownload.PREFS, Context.MODE_PRIVATE)
                        if (prefs.getLong(tag, -1L) == id) prefs.edit().clear().apply()
                        Log.w("UMBRA-UPDATE", "Removed unverified update download for $tag")
                    }
                } catch (_: Exception) {
                    // Verification already fails closed inside verify().
                } finally {
                    UpdateDownload.unwatch(appContext, id)
                    pending.finish()
                }
            }, "umbra-update-verify").start()
        }
    }
}
