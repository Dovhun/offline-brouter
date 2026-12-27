package com.offlinebrouter.storage

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Pure-JVM validation rules for imported PMTiles archives and custom .brf profiles.
 */
object FileStoreRules {

    const val MAX_BRF_BYTES = 100_000

    /** Exact authentic profiles bundled from abrensch/brouter v1.7.11 (protected from deletion). */
    val BUNDLED_PROFILES: List<String> = listOf(
        "trekking",
        "fastbike",
        "fastbike-verylowtraffic",
        "gravel",
        "mtb",
        "hiking-mountain",
        "shortest",
        "car-vario",
    )

    private val BUNDLED_SET: Set<String> = BUNDLED_PROFILES.toSet()
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")
    private val MULTI_UNDERSCORE = Regex("_+")

    fun isValidPmtilesV3Header(headerBytes: ByteArray): Boolean =
        PmtilesV3Codec.isValidHeaderMagic(headerBytes)

    /**
     * Sanitizes a user-provided .brf filename to a safe basename + ".brf", or returns null
     * if the name is empty, reserved, or collides with a bundled profile.
     */
    fun sanitizeBrfFileName(rawName: String): String? {
        val baseOnly = rawName.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .removeSuffix(".brf")
            .removeSuffix(".BRF")
        if (baseOnly.isEmpty()) return null

        val cleaned = MULTI_UNDERSCORE.replace(
            UNSAFE_CHARS.replace(baseOnly, "_"),
            "_",
        ).trimStart('.', '_', '-').trimEnd('.', '_', '-').take(56)

        if (cleaned.isEmpty() || cleaned.contains("..")) return null
        val lower = cleaned.lowercase()
        if (lower in BUNDLED_SET || lower == "lookups" ||
            lower.startsWith("custom_") || lower.startsWith("shared_")
        ) {
            return null
        }
        return "$cleaned.brf"
    }

    /**
     * Validates a custom .brf payload is non-empty, within size cap, and strictly valid UTF-8.
     */
    fun validateBrfContent(bytes: ByteArray): String {
        require(bytes.isNotEmpty()) { "Profile file is empty" }
        require(bytes.size <= MAX_BRF_BYTES) {
            "Profile exceeds maximum size of ${MAX_BRF_BYTES / 1000} KB"
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("Profile file must be valid UTF-8 text")
        }
    }

    fun canDeleteProfile(profileNameOrFile: String): Boolean {
        val trimmed = profileNameOrFile.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
            return false
        }
        val base = trimmed.removeSuffix(".brf").lowercase()
        if (base.isEmpty() || base == "lookups" || base == "lookups.dat") return false
        return base !in BUNDLED_SET
    }

    /** Atomically replaces [targetFile] with [tmpFile] without leaving a missing-file window. */
    fun atomicReplace(tmpFile: File, targetFile: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
