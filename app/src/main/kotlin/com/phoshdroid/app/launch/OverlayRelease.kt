package com.phoshdroid.app.launch

import com.phoshdroid.app.ai.MiniJson
import java.io.InputStream
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Why an overlay update did not happen. Every one of these leaves the previous overlay in place. */
class OverlayOtaException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Reason {
        /** No release asset (a 404): nothing has been published, or the repository is not reachable. */
        NOT_PUBLISHED,

        /** The network failed before the asset was complete. */
        NETWORK,

        /** No key is compiled in, so no signature can be trusted. */
        NO_TRUST_ROOT,

        /** The signature does not verify under any trusted key. */
        BAD_SIGNATURE,

        /** A correctly signed manifest this app cannot use (schema, field or name). */
        BAD_RELEASE,

        /** The release needs a newer app than the one installed. */
        APP_TOO_OLD,

        /** The release's generation is lower than what this device already has or has had: a rollback. */
        OLDER_GENERATION,

        /** The bundle's bytes are not the ones the signed manifest names (size, checksum). */
        BAD_DOWNLOAD,

        /** A tar member that is not a plain file at a valid overlay path. */
        UNSAFE_BUNDLE,

        /** The extracted files do not match the bundle's own manifest. */
        BAD_BUNDLE,

        /** This device could not store the download. */
        IO,
    }
}

/**
 * `overlay.json`, the manifest published beside an overlay bundle in a GitHub Release. Its detached
 * signature (`overlay.json.sig`) is checked over the exact bytes by [OverlayReleaseVerifier] *before*
 * this is parsed, so nothing in here is read from a document nobody vouched for.
 *
 * [generation] is the only number that orders overlays. [versionName] and [versionCode] are labels for
 * people and for the bundle's file name: the two APK flavours have unrelated `versionCode` lines, so no
 * decision may compare them. [minAppVersionCode] is a floor on the installed app's own `versionCode`.
 */
data class OverlayRelease(
    val versionName: String,
    val versionCode: Int,
    val generation: Int,
    val minAppVersionCode: Int,
    val bundle: String,
    val sha256: String,
    val size: Long,
    /**
     * Fingerprint ([OverlayTrust.fingerprint]) of the trusted key whose signature verified this manifest.
     * Not part of the JSON: [OverlayReleaseVerifier] sets it, [parse] leaves it empty. The generation
     * high-water mark is kept per signer (see [OverlayOtaStore.highWaterGeneration]).
     */
    val signer: String = "",
) {
    companion object {
        /** v2 added the required `generation`; a v1 manifest is refused rather than read without one. */
        const val SCHEMA = "omdroid-overlay-release-v2"
        const val MANIFEST_ASSET = "overlay.json"
        const val SIGNATURE_ASSET = "overlay.json.sig"

        /** A manifest is a few hundred bytes; the cap only stops a hostile server filling memory. */
        const val MAX_MANIFEST_BYTES = 16 * 1024

        /** A DER ECDSA P-256 signature is 70-72 bytes. */
        const val MAX_SIGNATURE_BYTES = 128

        /** The current bundle is ~22 MB compressed; this is the most the app will ever download. */
        const val MAX_BUNDLE_BYTES = 256L * 1024 * 1024

        private val NAME = Regex("[0-9A-Za-z][0-9A-Za-z._+-]{0,63}")
        private val HEX = Regex("[0-9a-f]{64}")

        fun bundleName(versionName: String, versionCode: Int): String = "overlay-$versionName-$versionCode.tar.zst"

        /** Parses a manifest whose signature has already been verified. Strict: a wrong field is an error. */
        fun parse(bytes: ByteArray): OverlayRelease {
            val root = try {
                MiniJson.parse(String(bytes, Charsets.UTF_8)) as? Map<*, *>
            } catch (e: IllegalArgumentException) {
                throw bad("Overlay manifest is not JSON: ${e.message}")
            } ?: throw bad("Overlay manifest is not an object")
            if (root["schema"] != SCHEMA) throw bad("Unsupported overlay manifest schema")
            val versionName = root["versionName"] as? String
            if (versionName == null || !NAME.matches(versionName)) throw bad("Invalid versionName")
            val versionCode = int(root, "versionCode", minimum = 1)
            val generation = int(root, "generation", minimum = 1)
            val minApp = int(root, "minAppVersionCode", minimum = 0)
            val bundle = root["bundle"] as? String
            if (bundle != bundleName(versionName, versionCode)) {
                throw bad("Bundle must be named ${bundleName(versionName, versionCode)}")
            }
            val sha = root["sha256"] as? String
            if (sha == null || !HEX.matches(sha)) throw bad("Invalid bundle sha256")
            val size = root["size"] as? Long
            if (size == null || size !in 1..MAX_BUNDLE_BYTES) throw bad("Invalid bundle size")
            return OverlayRelease(versionName, versionCode, generation, minApp, bundle, sha, size)
        }

        private fun int(root: Map<*, *>, key: String, minimum: Int): Int {
            val value = root[key] as? Long
            if (value == null || value < minimum || value > Int.MAX_VALUE) throw bad("Invalid $key")
            return value.toInt()
        }

        private fun bad(message: String) = OverlayOtaException(OverlayOtaException.Reason.BAD_RELEASE, message)
    }
}

/**
 * What this installed app knows about itself, for every overlay decision.
 *
 * @param versionCode the APK's own `versionCode`: only ever compared with a release's `minAppVersionCode`.
 * @param baselineGeneration the generation of the overlay this APK carries in its assets (0 until a
 *   release says otherwise: `OVERLAY_BASELINE_GENERATION` in `app/build.gradle.kts`). A downloaded overlay
 *   is used only while its generation is higher, so an app update that catches up retires it.
 */
data class OverlayInstall(val versionCode: Int, val baselineGeneration: Int)

/** The public keys the app trusts to sign overlay releases. The private half is never in the repository. */
object OverlayTrust {
    const val PUBLIC_KEY_ASSET = "overlay-pubkey.pem"

    // secp256r1 group order; with a 256-bit field it pins the curve without a named-curve lookup,
    // which Android and the JVM spell differently.
    private val P256_ORDER = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
    private val BLOCK = Regex("-----BEGIN PUBLIC KEY-----([^-]*)-----END PUBLIC KEY-----")

    /**
     * Every `PUBLIC KEY` block in [pem], each of which must be an ECDSA P-256 key. A file with more than
     * one block is a key ring: that is how a rotation overlaps (see docs/omarchy/overlay-ota.md).
     * Anything else (RSA, another curve, a block that does not decode) throws, so a mistaken key file
     * disables the feature loudly instead of trusting something unintended.
     */
    fun parseKeys(pem: String): List<PublicKey> = BLOCK.findAll(pem).map { match ->
        val der = try {
            Base64.getMimeDecoder().decode(match.groupValues[1])
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Overlay public key is not base64", e)
        }
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        } catch (e: GeneralSecurityException) {
            throw IllegalArgumentException("Overlay public key is not an EC key", e)
        }
        val params = (key as? ECPublicKey)?.params
        require(params != null && params.curve.field.fieldSize == 256 && params.order == P256_ORDER) {
            "Overlay public key is not ECDSA P-256"
        }
        key
    }.toList()

    fun parseKeys(input: InputStream): List<PublicKey> = parseKeys(input.readBytes().toString(Charsets.US_ASCII))

    /**
     * A name for a trusted key that does not depend on how a provider serialises it: SHA-256 over the curve
     * and the public point. Two spellings of one key agree; two keys never do.
     */
    fun fingerprint(key: PublicKey): String {
        val point = (key as ECPublicKey).w
        val text = "p256:${point.affineX.toString(16)}:${point.affineY.toString(16)}"
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Checks `overlay.json.sig` over `overlay.json` with ECDSA P-256 / SHA-256 (`SHA256withECDSA`, a DER
 * signature, which is what `openssl dgst -sha256 -sign` writes), and only then parses the manifest.
 */
class OverlayReleaseVerifier(private val trustedKeys: List<PublicKey>) {
    val hasTrustRoot: Boolean get() = trustedKeys.isNotEmpty()

    /** [OverlayTrust.fingerprint] of every key in the ring: who may sign, and whose generation marks still count. */
    val signerFingerprints: Set<String> = trustedKeys.map(OverlayTrust::fingerprint).toSet()

    fun verify(manifest: ByteArray, signature: ByteArray): OverlayRelease {
        if (trustedKeys.isEmpty()) {
            throw OverlayOtaException(OverlayOtaException.Reason.NO_TRUST_ROOT, "This build carries no overlay signing key")
        }
        if (manifest.isEmpty() || manifest.size > OverlayRelease.MAX_MANIFEST_BYTES ||
            signature.isEmpty() || signature.size > OverlayRelease.MAX_SIGNATURE_BYTES
        ) {
            throw OverlayOtaException(OverlayOtaException.Reason.BAD_SIGNATURE, "Overlay manifest or signature has an impossible size")
        }
        val signer = trustedKeys.firstOrNull { verifies(it, manifest, signature) }
            ?: throw OverlayOtaException(OverlayOtaException.Reason.BAD_SIGNATURE, "Overlay manifest signature does not verify")
        return OverlayRelease.parse(manifest).copy(signer = OverlayTrust.fingerprint(signer))
    }

    private fun verifies(key: PublicKey, manifest: ByteArray, signature: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(manifest)
            verify(signature)
        }
    } catch (_: GeneralSecurityException) {
        // A malformed DER signature surfaces as SignatureException; it is just "not verified".
        false
    }
}
