package com.minimumviablegrind.millstone.org

import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedSource
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID

internal data class OrgSource(val filename: String, val bytes: ByteArray)

internal sealed interface OrgParseResult {
    val diagnostics: List<ImportDiagnostic>

    data class Parsed(
        val sources: List<ImportedSource>,
        val entries: List<ImportedEntry>,
        override val diagnostics: List<ImportDiagnostic>,
    ) : OrgParseResult

    data class Rejected(override val diagnostics: List<ImportDiagnostic>) : OrgParseResult
}

internal object OrgParser {
    const val MAX_FILES = 256
    const val MAX_FILE_BYTES = 2 * 1024 * 1024
    const val MAX_SNAPSHOT_BYTES = 16 * 1024 * 1024

    fun parse(sources: List<OrgSource>): OrgParseResult {
        if (sources.size > MAX_FILES) return reject("too_many_files", "At most $MAX_FILES Org files are supported")
        if (sources.sumOf { it.bytes.size.toLong() } > MAX_SNAPSHOT_BYTES) {
            return reject("snapshot_too_large", "Org sources exceed $MAX_SNAPSHOT_BYTES bytes in total")
        }

        val metadata = mutableListOf<ImportedSource>()
        val drafts = mutableListOf<OrgHeading>()
        val diagnostics = mutableListOf<ImportDiagnostic>()
        val filenames = mutableSetOf<String>()
        val digest = MessageDigest.getInstance("SHA-256")
        for (source in sources.sortedBy(OrgSource::filename)) {
            val filename = source.filename
            if (!filenames.add(filename)) return reject("duplicate_source", "Source filename must be unique", filename)
            if (source.bytes.size > MAX_FILE_BYTES) {
                return reject("file_too_large", "Org file exceeds $MAX_FILE_BYTES bytes", filename)
            }
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(source.bytes))
                    .toString()
                    .removePrefix("\uFEFF")
            } catch (_: CharacterCodingException) {
                return reject("invalid_utf8", "Org source is not valid UTF-8", filename)
            }
            val fingerprint = digest.digest(source.bytes).toHexString()
            metadata += ImportedSource(filename, fingerprint, source.bytes.size.toLong())
            drafts += OrgFileReader(filename, diagnostics).read(text)
        }

        flagDuplicateIds(drafts)
        val entries = drafts.mapNotNull { heading ->
            val entry = readEntry(heading)
            diagnostics += heading.diagnostics
            entry
        }
        return OrgParseResult.Parsed(
            metadata,
            entries,
            diagnostics.sortedWith(compareBy(ImportDiagnostic::filename, ImportDiagnostic::line)),
        )
    }

    private fun flagDuplicateIds(drafts: List<OrgHeading>) {
        val claimsById = mutableMapOf<UUID, MutableMap<OrgHeading, Int>>()
        for (heading in drafts) {
            for (claim in heading.idClaims) {
                val id = parseOrgId(claim.value) ?: continue
                claimsById.getOrPut(id, ::linkedMapOf).putIfAbsent(heading, claim.line)
            }
        }
        for ((id, claims) in claimsById) {
            if (claims.size < 2) continue
            for ((heading, line) in claims) {
                heading.error("duplicate_id", "ID $id is used by more than one heading", line)
            }
        }
    }

    private fun reject(code: String, message: String, filename: String? = null) =
        OrgParseResult.Rejected(listOf(ImportDiagnostic(DiagnosticSeverity.Error, code, message, filename)))
}
