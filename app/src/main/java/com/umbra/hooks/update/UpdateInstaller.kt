package com.umbra.hooks.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.umbra.hooks.core.ApkDigest
import java.io.File
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL

/**
 * NexAlloy-style self-update: download with visible progress inside the
 * update dialog, verify SHA-256 and signer, then install through
 * PackageInstaller. USER_ACTION_NOT_REQUIRED (API 31+) lets a self-update
 * install without another prompt when the system allows it; otherwise the
 * STATUS_PENDING_USER_ACTION confirmation is launched. The APK lives in
 * Umbra's cache, never in Downloads, and is deleted after success.
 *
 * Entry requires a single-use grant token from [UpdateClaims]; the tag is
 * revalidated against the verified release here, so no caller-supplied URL
 * or digest is ever trusted.
 */
class UpdateInstallActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var handle: UpdateDialog.Handle? = null
    private var update: AppUpdate? = null
    @Volatile private var cancelled = false
    private var started = false
    private var requestingPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tag = intent.getStringExtra(EXTRA_TAG)
        val token = intent.getStringExtra(EXTRA_TOKEN)
        val validated = savedInstanceState?.getBoolean("validated") == true
        if (tag == null || token == null ||
            (!validated && !UpdateClaims.consumeDownload(token, tag))) {
            finish(); return
        }
        requestingPermission = savedInstanceState?.getBoolean("requestingPermission") == true
        Thread({
            val found = UpdateRepository.check(applicationContext)?.update
                ?.takeIf { it.tag == tag }?.let { UpdateRules.verified(it) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (found == null) { finish(); return@post }
                update = found
                handle = UpdateDialog.showHandle(
                    this, UpdateRepository.installedVersion(this), found,
                    onUpdate = { start() },
                    onIgnore = { cancelled = true; finish() })
                handle?.dialog?.setOnDismissListener { if (!started) finish() }
                start()
            }
        }, "umbra-update-resolve").start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("validated", true)
        outState.putBoolean("requestingPermission", requestingPermission)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        UpdateInstaller.foreground = WeakReference(this)
        UpdateInstaller.pendingConfirmation?.let { confirmation ->
            UpdateInstaller.pendingConfirmation = null
            runCatching { startActivity(confirmation) }
        }
        if (requestingPermission) {
            requestingPermission = false
            if (canInstall()) start() else fail("Install permission was not granted.")
        }
    }

    override fun onDestroy() {
        // Kept through onPause so the status receiver can still finish us
        // after the system confirmation activity covered this one.
        if (UpdateInstaller.foreground?.get() === this) UpdateInstaller.foreground = null
        super.onDestroy()
    }

    private fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()

    private fun start() {
        val target = update ?: return
        if (started) return
        if (!canInstall()) {
            if (!requestingPermission) {
                requestingPermission = true
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", packageName, null)))
                }.onFailure { requestingPermission = false; fail("Could not open install settings.") }
            }
            return
        }
        started = true
        cancelled = false
        handle?.progress(0)
        Thread({ downloadAndInstall(target) }, "umbra-update-download").start()
    }

    private fun downloadAndInstall(target: AppUpdate) {
        try {
            val apk = UpdateInstaller.apkFile(this, target.tag)
            val expected = UpdateRules.validDigest(target.sha256)
                ?: throw IllegalStateException("digest")
            if (!apk.isFile || !UpdateRules.digestEquals(expected, ApkDigest.sha256(apk))) {
                download(target, apk)
            }
            if (cancelled) return
            val verdict = UpdateRules.verdict(expected, ApkDigest.sha256(apk),
                if (Build.VERSION.SDK_INT >= 28) UpdateSigner.matchesInstalled(this, apk) else null,
                Build.VERSION.SDK_INT >= 28)
            when (verdict) {
                UpdateRules.DownloadVerdict.ACCEPT -> Unit
                UpdateRules.DownloadVerdict.REJECT -> {
                    apk.delete()
                    fail("The update is not signed by the installed app's key.")
                    return
                }
                UpdateRules.DownloadVerdict.REDOWNLOAD -> {
                    apk.delete()
                    fail("The downloaded file did not match its SHA-256.")
                    return
                }
            }
            main.post { handle?.installing() }
            UpdateInstaller.stage(this, target.tag, apk)
        } catch (_: Exception) {
            if (!cancelled) fail("Download failed. Check the connection and retry.")
        }
    }

    private fun download(target: AppUpdate, apk: File) {
        val name = UpdateRules.apkName(target.tag)
        val url = UpdateRules.downloadUrl(target.tag, name, target.downloadUrl.orEmpty())
            ?: throw IllegalStateException("url")
        apk.parentFile?.mkdirs()
        val part = File(apk.parentFile, apk.name + ".part")
        var connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "Umbra")
        try {
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val total = connection.contentLengthLong
            var downloaded = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                part.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled) throw InterruptedException()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        val percent = UpdateRules.progressPercent(downloaded, total)
                        if (percent != null && percent != lastPercent) {
                            lastPercent = percent
                            main.post { handle?.progress(percent) }
                        }
                    }
                }
            }
            check(downloaded > 0 && (total < 0 || downloaded == total)) { "incomplete" }
            apk.delete()
            check(part.renameTo(apk)) { "rename" }
        } finally {
            connection.disconnect()
            part.delete()
        }
    }

    internal fun onInstallFinished(status: Int) {
        main.post {
            if (isFinishing || isDestroyed) return@post
            if (status == PackageInstaller.STATUS_SUCCESS ||
                status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                handle?.dialog?.dismiss()
                finish()
            } else {
                started = false
                handle?.error("Installation failed. Retry or use the release page.")
            }
        }
    }

    private fun fail(message: String) {
        main.post {
            started = false
            if (!isFinishing && !isDestroyed) handle?.error(message)
        }
    }

    companion object {
        const val EXTRA_TAG = "tag"
        const val EXTRA_TOKEN = "token"
    }
}

internal object UpdateInstaller {
    private const val PREFS = "umbra_install"
    var foreground: WeakReference<UpdateInstallActivity>? = null
    @Volatile var pendingConfirmation: Intent? = null

    fun apkFile(context: Context, tag: String): File =
        File(File(context.cacheDir, "update"), UpdateRules.apkName(tag))

    fun stage(context: Context, tag: String, apk: File) {
        val installer = context.packageManager.packageInstaller
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existingId = if (prefs.getString("tag", null) == tag) prefs.getInt("session", -1) else -1
        if (installer.getSessionInfo(existingId)?.isSealed == true) return
        installer.mySessions.filter { it.appPackageName == context.packageName }
            .forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                prefs.edit().putString("tag", tag).putInt("session", sessionId).commit()
                val callback = Intent(context, UpdateInstallStatusReceiver::class.java)
                    .putExtra(UpdateInstallActivity.EXTRA_TAG, tag)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val status = PendingIntent.getBroadcast(context, sessionId, callback, flags)
                session.commit(status.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
    }

    fun sessionId(context: Context, tag: String): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.getString("tag", null) == tag) prefs.getInt("session", -1) else -1
    }

    fun clearSession(context: Context, tag: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("tag", null) == tag) prefs.edit().clear().apply()
    }
}

class UpdateInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val tag = intent.getStringExtra(UpdateInstallActivity.EXTRA_TAG) ?: return
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (sessionId == -1 || sessionId != UpdateInstaller.sessionId(context, tag)) return
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            val activity = UpdateInstaller.foreground?.get()
            if (activity != null && !activity.isFinishing) {
                runCatching { activity.startActivity(confirmation) }
                    .onFailure { UpdateInstaller.pendingConfirmation = confirmation }
            } else {
                // Kept for the activity's next resume, like NexAlloy.
                UpdateInstaller.pendingConfirmation = confirmation
            }
            return
        }
        UpdateInstaller.clearSession(context, tag)
        if (status == PackageInstaller.STATUS_SUCCESS) {
            UpdateInstaller.apkFile(context, tag).delete()
        }
        UpdateInstaller.foreground?.get()?.onInstallFinished(status)
    }
}
