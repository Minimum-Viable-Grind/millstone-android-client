package com.minimumviablegrind.millstone.automation

import com.minimumviablegrind.millstone.domain.ImportedScript
import com.minimumviablegrind.millstone.sync.MAX_SCRIPT_BYTES
import com.minimumviablegrind.millstone.sync.SharedTree
import com.minimumviablegrind.millstone.sync.named
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal data class ScriptIdentity(val root: String, val filename: String, val fingerprint: String)

internal fun interface ScriptSource {
    suspend fun verifiedBytes(identity: ScriptIdentity): ByteArray
}

internal class SharedScriptSource(private val tree: SharedTree) : ScriptSource {
    override suspend fun verifiedBytes(identity: ScriptIdentity): ByteArray {
        val bytes = try {
            withTimeoutOrNull(5_000) {
                val root = tree.root(identity.root)
                val inbox = tree.children(root).named("inbox")?.takeIf { it.directory }
                    ?: throw LuaFailure("inbox_unavailable")
                val script = tree.children(inbox).named(identity.filename)?.takeUnless { it.directory }
                    ?: throw LuaFailure("missing_script")
                tree.read(script, MAX_SCRIPT_BYTES)
            } ?: throw LuaFailure("source_timeout")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: LuaFailure) {
            throw failure
        } catch (_: Exception) {
            throw LuaFailure("source_unavailable")
        }
        if (bytes.size > MAX_SCRIPT_BYTES || fingerprint(bytes) != identity.fingerprint) {
            throw LuaFailure("source_changed_reimport")
        }
        return bytes
    }
}

@OptIn(ExperimentalStdlibApi::class)
internal fun fingerprint(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

internal fun ImportedScript.identity(root: String) = fingerprint?.let { ScriptIdentity(root, filename, it) }
