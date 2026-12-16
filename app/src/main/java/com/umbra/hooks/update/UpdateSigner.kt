package com.umbra.hooks.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.umbra.hooks.core.ApkDigest
import java.io.File

/**
 * Compares a downloaded APK's signing certificates with the installed app's.
 * The system installer enforces signer continuity too; checking here keeps an
 * authentic-but-differently-signed file (e.g. against a locally built install)
 * from being presented as ready, and catches a substituted file even if its
 * digest somehow matched.
 */
internal object UpdateSigner {
    /**
     * True or false when both signer sets are readable; null when unknown
     * (unparseable archive, no certificates reported, lookup failure). The
     * caller decides whether unknown may pass — see [UpdateRules.verdict].
     * A readable archive for a different package is a definite false.
     */
    @Suppress("DEPRECATION")
    fun matchesInstalled(context: Context, apk: File): Boolean? = runCatching {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28)
            PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = signerDigests(manager.getPackageInfo(context.packageName, flags))
            ?: return null
        val candidateInfo = manager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: return null
        if (candidateInfo.packageName != context.packageName) return false
        val candidate = signerDigests(candidateInfo) ?: return null
        UpdateRules.signersMatch(installed, candidate)
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String>? {
        // GET_SIGNING_CERTIFICATES exists from API 28; below that the legacy
        // signatures may be empty for v2-only APKs, which reads as unknown.
        val signatures = if (Build.VERSION.SDK_INT >= 28)
            info.signingInfo?.apkContentsSigners else info.signatures
        if (signatures.isNullOrEmpty()) return null
        return signatures.map { ApkDigest.sha256(it.toByteArray()) }.toSet()
    }
}
