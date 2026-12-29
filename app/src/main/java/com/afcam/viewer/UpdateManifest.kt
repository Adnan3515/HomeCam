package com.afcam.viewer

import com.google.gson.JsonParser
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature

/**
 * `update.json` in a GitHub release: what the APK must be. It is signed (`update.json.sig`) with the same key the
 * app itself is signed with, so a changed release – even by someone who got into the GitHub account – is refused.
 * No Android classes here, so it can be unit-tested.
 */
data class UpdateManifest(
    val versionCode: Int, val versionName: String, val minSdk: Int, val apk: String, val size: Long, val sha256: String,
) {
    companion object {
        const val PACKAGE = "com.homecam.viewer"

        /** Reads a manifest; throws with a clear text if it isn't genuine or is incomplete. */
        fun verified(json: ByteArray, signatureBase64: String, key: PublicKey): UpdateManifest {
            val sig = runCatching { decode64(signatureBase64) }.getOrNull() ?: error("The release's signature can't be read")
            val ok = runCatching {
                Signature.getInstance(if (key.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA")
                    .run { initVerify(key); update(json); verify(sig) }
            }.getOrDefault(false)
            check(ok) { "The release isn't signed by the maker of this app. It was not downloaded." }
            val o = JsonParser.parseString(String(json)).asJsonObject
            check(o.get("package")?.asString == PACKAGE) { "The release is for a different app" }
            return UpdateManifest(
                o.get("versionCode").asInt, o.get("versionName").asString, o.get("minSdk").asInt,
                o.get("apk").asString, o.get("size").asLong, o.get("sha256").asString.lowercase(),
            )
        }

        fun sha256(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

        /** Compares "1.2" with "v1.10"; > 0 when [a] is newer. */
        fun compareVersions(a: String, b: String): Int {
            fun parts(v: String) = v.trim().removePrefix("v").split(".", "-").map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
            val x = parts(a); val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
                if (d != 0) return d
            }
            return 0
        }

        /** Base64 without java.util.Base64 (which needs Android 8; this app runs on Android 7). */
        private fun decode64(t: String): ByteArray {
            val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = java.io.ByteArrayOutputStream(); var v = 0; var bits = 0
            for (c in t) {
                if (c == '=' || c.isWhitespace()) continue
                val i = abc.indexOf(c); require(i >= 0)
                v = (v shl 6) or i; bits += 6
                if (bits >= 8) { bits -= 8; out.write((v shr bits) and 0xff); v = v and ((1 shl bits) - 1) }
            }
            return out.toByteArray()
        }
    }
}
