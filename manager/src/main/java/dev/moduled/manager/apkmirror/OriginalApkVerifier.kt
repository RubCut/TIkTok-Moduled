package dev.moduled.manager.apkmirror

import com.android.apksig.ApkVerifier
import dev.moduled.patcher.ApkAnalysis
import dev.moduled.patcher.ApkSet
import java.io.File
import java.io.IOException
import java.security.MessageDigest

object OriginalApkVerifier {
    fun verifyBundle(input: ApkSet, expected: MirrorApk) {
        val base = input.base
        if (base.packageId != ApkMirrorClient.PACKAGE || base.versionCode != expected.variant.versionCode ||
            base.versionName != expected.variant.version || input.members.any { it.alreadyPatched() }) {
            throw IOException("Downloaded bundle is not the expected original TikTok version")
        }
        input.members.forEach { member ->
            if (ApkSet.signerFingerprints(member.file) != setOf(ApkMirrorClient.SIGNER_SHA256)) {
                throw IOException("Bundle APK is not signed with the original TikTok certificate")
            }
        }
    }

    fun verify(file: File, expected: MirrorApk, analysis: ApkAnalysis, sdk: Int) {
        if (analysis.packageId != ApkMirrorClient.PACKAGE || analysis.versionCode != expected.variant.versionCode ||
            analysis.versionName != expected.variant.version || analysis.looksLikeSplit || analysis.alreadyPatched()) {
            throw IOException("Downloaded file is not the expected standalone original TikTok APK")
        }
        val signature = ApkVerifier.Builder(file).setMaxCheckedPlatformVersion(sdk).build().verify()
        if (!signature.isVerified || signature.signerCertificates.isEmpty()) throw IOException("Original APK signature is invalid")
        if (signature.signerCertificates.any { certificate ->
                MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                    .joinToString("") { "%02x".format(it.toInt() and 255) } != ApkMirrorClient.SIGNER_SHA256
            }) throw IOException("Downloaded APK is not signed with the original TikTok certificate")
    }
}
