package com.minimumviablegrind.millstone.sync

import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportedScript
import com.minimumviablegrind.millstone.domain.ImportedSnapshot
import com.minimumviablegrind.millstone.org.OrgParseResult
import com.minimumviablegrind.millstone.org.OrgParser
import com.minimumviablegrind.millstone.org.OrgSource
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface SnapshotRead {
    data class Ready(val snapshot: ImportedSnapshot, val diagnostics: List<ImportDiagnostic>) : SnapshotRead
    data class Failed(val diagnostics: List<ImportDiagnostic>) : SnapshotRead
}

internal class SnapshotReader(private val storage: SharedTree) {
    suspend fun prepareRoot(treeUri: String) {
        folders(treeUri)
    }

    suspend fun read(treeUri: String): SnapshotRead {
        val folders = folders(treeUri)
        val files = inboxFiles(folders.inbox)
        val org = mutableListOf<OrgSource>()
        val scripts = mutableListOf<ImportedScript>()
        var orgBytes = 0
        var scriptBytes = 0
        val digest = MessageDigest.getInstance("SHA-256")
        for (file in files) {
            currentCoroutineContext().ensureActive()
            if (file.name.endsWith(".org")) {
                if (org.size == OrgParser.MAX_FILES) throw inboxLimit()
                val bytes = readFile(file, minOf(OrgParser.MAX_FILE_BYTES, OrgParser.MAX_SNAPSHOT_BYTES - orgBytes))
                orgBytes += bytes.size
                org += OrgSource(file.name, bytes)
            } else {
                if (scripts.size == MAX_SCRIPTS) throw inboxLimit()
                val bytes = readFile(file, minOf(MAX_SCRIPT_BYTES, MAX_SNAPSHOT_SCRIPT_BYTES - scriptBytes))
                scriptBytes += bytes.size
                validateScriptEncoding(file.name, bytes)
                scripts += ImportedScript(file.name, digest.digest(bytes).toHexString(), bytes.size.toLong())
            }
        }
        if (inboxFiles(folders.inbox) != files) throw changedInbox()
        val parsed = when (val result = OrgParser.parse(org)) {
            is OrgParseResult.Parsed -> result
            is OrgParseResult.Rejected -> return SnapshotRead.Failed(result.diagnostics)
        }
        val diagnostics = parsed.diagnostics.toMutableList()
        val scriptNames = scripts.mapTo(mutableSetOf(), ImportedScript::filename)
        val soundPaths = mutableMapOf<String, Boolean>()
        val directoryListings = mutableMapOf<String, List<SharedDocument>>()
        val entries = parsed.entries.map { entry ->
            if (entry.scriptFilename != null && entry.scriptFilename !in scriptNames) {
                diagnostics += ImportDiagnostic(
                    DiagnosticSeverity.Error, "missing_script", "Script file is missing from inbox",
                    entry.sourceFilename, entry.line,
                )
            }
            val sound = entry.reminder.sound
            if (sound == "default" || soundPaths.getOrPut(sound) {
                    assetExists(folders.sounds, sound, directoryListings)
                }) {
                entry
            } else {
                diagnostics += ImportDiagnostic(
                    DiagnosticSeverity.Warning, "missing_sound", "Sound file is missing. Using the default sound",
                    entry.sourceFilename, entry.line,
                )
                entry.copy(reminder = entry.reminder.copy(sound = "default"))
            }
        }
        if (inboxFiles(folders.inbox) != files) throw changedInbox()
        return SnapshotRead.Ready(
            ImportedSnapshot(parsed.sources, entries, scripts),
            diagnostics.sortedWith(compareBy(ImportDiagnostic::filename, ImportDiagnostic::line)),
        )
    }

    private suspend fun folders(treeUri: String): Folders {
        val root = storage.root(treeUri)
        val children = storage.children(root)
        suspend fun directory(name: String): SharedDocument {
            val document = children.named(name) ?: storage.createDirectory(root, name)
            if (!document.directory || document.name != name) {
                throw StorageProblem("expected_directory", "Expected a directory in the selected folder", name)
            }
            return document
        }
        val inbox = directory("inbox")
        directory("outbox")
        val sounds = directory("sounds")
        directory("wallpapers")
        return Folders(inbox, sounds)
    }

    private suspend fun inboxFiles(inbox: SharedDocument): List<SharedDocument> {
        val files = storage.children(inbox)
            .filter { !it.directory && (it.name.endsWith(".org") || it.name.endsWith(".lua")) }
            .sortedBy(SharedDocument::name)
        if (files.zipWithNext().any { (first, second) -> first.name == second.name }) {
            throw StorageProblem("ambiguous_document", "Inbox has duplicate filenames", "inbox")
        }
        if (files.any { it.name.any { char -> char == '/' || char == '\\' || char.isISOControl() } }) {
            throw StorageProblem("invalid_filename", "Inbox contains an invalid filename", "inbox")
        }
        return files
    }

    private suspend fun readFile(document: SharedDocument, limit: Int): ByteArray {
        val bytes = storage.read(document, limit)
        if (bytes.size > limit) throw inboxLimit()
        if (document.size != null && document.size != bytes.size.toLong()) throw changedInbox()
        return bytes
    }

    private suspend fun assetExists(
        root: SharedDocument,
        path: String,
        listings: MutableMap<String, List<SharedDocument>>,
    ): Boolean {
        var current = root
        for (part in path.split('/')) {
            if (!current.directory) return false
            current = listings.getOrPut(current.uri) { storage.children(current) }.named(part) ?: return false
        }
        return !current.directory
    }

    private fun validateScriptEncoding(filename: String, bytes: ByteArray) {
        try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
        } catch (_: CharacterCodingException) {
            throw StorageProblem("invalid_utf8", "Lua source is not valid UTF-8", filename)
        }
    }

    private fun changedInbox() = StorageProblem(
        "inbox_changed", "Inbox changed during reading. Retry after the transfer finishes", "inbox",
    )

    private fun inboxLimit() = StorageProblem("inbox_too_large", "Inbox exceeds the import size or file count limit")

    private data class Folders(val inbox: SharedDocument, val sounds: SharedDocument)

    private companion object {
        const val MAX_SCRIPTS = 256
        const val MAX_SNAPSHOT_SCRIPT_BYTES = 8 * 1024 * 1024
    }
}

internal const val MAX_SCRIPT_BYTES = 256 * 1024
