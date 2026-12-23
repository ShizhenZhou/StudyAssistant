package com.zsz.studyassistant.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Only documents returned with a previously absent ID become owned by this writer. */
object BackupDocuments {
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private const val LEDGER = "backup_job_sets"
    private const val PARTS = "backup_job_parts_"
    private data class Child(val id: String, val name: String, val size: Long)
    private data class ManualVolume(val id: String, val name: String, val source: File)
    private fun children(c: Context, tree: Uri): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cursor = c.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null)
            ?: throw BackupWriteException("data.autoBackup.folderMissing")
        return cursor.use { buildList { while (it.moveToNext()) add(Child(it.getString(0), it.getString(1) ?: "", if (it.isNull(2)) -1 else it.getLong(2))) } }
    }
    private fun doc(tree: Uri, id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    suspend fun writeSingle(context: Context, source: File, uri: Uri, check: () -> Unit = {}) = withContext(Dispatchers.IO) {
        check()
        // An unknown size is not proof of emptiness. Read before opening any truncating stream.
        val existing = context.contentResolver.openInputStream(uri) ?: throw BackupWriteException("data.autoBackup.writeFailed")
        existing.use { if (it.read() != -1) throw BackupWriteException("data.autoBackup.createFailed") }
        check()
        BackupStreamCopy.writeAndVerify({ source.inputStream() }, { context.contentResolver.openOutputStream(uri, "wt") }, { context.contentResolver.openInputStream(uri) }, check)
    }

    suspend fun writeSet(context: Context, set: BackupArchive.ArchiveSet, tree: Uri, automatic: Boolean, check: () -> Unit = {}): AutoBackup.Result = withContext(Dispatchers.IO) {
        writeVerifiedSet(context, set, tree, automatic, check, discardIncompleteManual = !automatic)
        val pruned = if (automatic) trimVerifiedSet(context, tree, set.setId, check) else 0
        check()
        clearVerifiedCheckpoint(context, set.setId)
        AutoBackup.Result(true, BackupNames.fileName(set.snapshotAt, automatic, 0, set.files.size), pruned)
    }

    internal suspend fun writeVerifiedSet(context: Context, set: BackupArchive.ArchiveSet, tree: Uri, automatic: Boolean,
        check: () -> Unit, discardIncompleteManual: Boolean = false) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val checkpointKey = PARTS + set.setId
        val checkpoint = runCatching { JSONObject(prefs(context).getString(checkpointKey, "{}")!!) }.getOrDefault(JSONObject())
        val sameTree = checkpoint.optString("tree") == tree.toString()
        val parts = if (sameTree) checkpoint.optJSONArray("parts") ?: JSONArray() else JSONArray()
        val owned = mutableListOf<Uri>()
        val manualVolumes = mutableListOf<ManualVolume>()
        var finalVolume: Uri? = null
        var completed = false
        try {
            check()
            val before = children(context, tree).map { it.id }.toMutableSet()
            val parent = doc(tree, DocumentsContract.getTreeDocumentId(tree))
            val finalParts = JSONArray()
            for ((index, file) in set.files.withIndex()) {
                check()
                val previous = parts.optJSONObject(index)
                var uri: Uri? = null
                if (previous != null && previous.optString("file") == file.name) {
                    val candidate = doc(tree, previous.getString("id"))
                    val valid = runCatching {
                        val input = resolver.openInputStream(candidate) ?: throw IOException()
                        input.use { MessageDigest.isEqual(BackupStreamCopy.digest(file.inputStream(), check), BackupStreamCopy.digest(it, check)) }
                    }.getOrDefault(false)
                    check()
                    if (valid) {
                        uri = candidate
                        if (index == set.files.lastIndex) finalVolume = candidate
                    }
                }
                if (uri == null) {
                    val name = BackupNames.fileName(set.snapshotAt, automatic, index, set.files.size)
                    val made = DocumentsContract.createDocument(resolver, parent, "application/zip", name)
                        ?: throw BackupWriteException("data.autoBackup.createFailed")
                    val id = DocumentsContract.getDocumentId(made)
                    if (id in before) throw BackupWriteException("data.autoBackup.createFailed")
                    before.add(id)
                    owned.add(made)
                    uri = made
                    if (index == set.files.lastIndex) finalVolume = made
                    if (discardIncompleteManual) {
                        val name = runCatching {
                            resolver.query(made, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                                DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use {
                                if (it.moveToFirst() && !it.isNull(1) && it.getLong(1) == 0L) it.getString(0) else null
                            }
                        }.getOrNull()
                        if (!name.isNullOrEmpty()) manualVolumes += ManualVolume(id, name, file)
                    }
                    BackupStreamCopy.writeAndVerify({ file.inputStream() }, { resolver.openOutputStream(made, "wt") }, { resolver.openInputStream(made) }, check)
                }
                val id = DocumentsContract.getDocumentId(uri)
                val size = file.length()
                val sha = hex(BackupStreamCopy.digest(file.inputStream(), check))
                val entry = JSONObject().put("id", id).put("file", file.name).put("length", size).put("sha", sha)
                finalParts.put(entry)
                // Commit after every closed and verified volume. Unfinished volume is never reused.
                check()
                checkpoint.put("tree", tree.toString()).put("parts", finalParts)
                if (!prefs(context).edit().putString(checkpointKey, checkpoint.toString()).commit()) throw IOException("checkpoint")
            }
            check()
            val previousSets = ledger(context)
            val sets = JSONArray()
            val currentIds = (0 until finalParts.length()).map { finalParts.getJSONObject(it).getString("id") }.toSet()
            val superseded = mutableSetOf<String>()
            for (i in 0 until previousSets.length()) {
                val existing = previousSets.getJSONObject(i)
                if (automatic && existing.optString("id") == set.setId && existing.optString("tree") == tree.toString()) {
                    val oldParts = existing.optJSONArray("parts") ?: JSONArray()
                    for (j in 0 until oldParts.length()) oldParts.optJSONObject(j)?.optString("id")?.takeIf { it.isNotEmpty() && it !in currentIds }?.let { superseded.add(it) }
                } else sets.put(existing)
            }
            if (automatic) sets.put(JSONObject().put("id", set.setId).put("at", set.snapshotAt).put("tree", tree.toString())
                .put("automatic", true).put("complete", true).put("parts", finalParts))
            // A rewritten/recycled old document stays protected even after the current ledger moves to a replacement ID.
            BackupRetention.protectDocuments(context, tree, superseded)
            check()
            if (!prefs(context).edit().putString(LEDGER, sets.toString()).commit()) throw IOException("ledger")
            completed = true
        } finally {
            if (!completed && !discardIncompleteManual) {
                // WorkManager backups may resume from completed volume checkpoints.
                val persisted = runCatching { JSONObject(prefs(context).getString(checkpointKey, "{}")!!).optJSONArray("parts") }.getOrNull()
                val saved = (0 until (persisted?.length() ?: 0)).map { persisted!!.getJSONObject(it).getString("id") }.toSet()
                for (uri in owned) if (DocumentsContract.getDocumentId(uri) !in saved) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            } else if (!completed && discardIncompleteManual && manualVolumes.isNotEmpty() && parts.length() < set.files.size) {
                // A complete final volume can make the manual set usable even if committing the ledger failed.
                val removed = removeIncompleteManualVolumes(context, tree, manualVolumes, finalVolume)
                if (removed == owned.size && parts.length() == 0) clearVerifiedCheckpoint(context, set.setId)
            }
        }
    }

    private fun removeIncompleteManualVolumes(context: Context, tree: Uri, volumes: List<ManualVolume>, finalVolume: Uri?): Int {
        val listed = runCatching { children(context, tree).groupBy { it.id } }.getOrNull() ?: return 0
        val resolver = context.contentResolver
        val finalId = finalVolume?.let(DocumentsContract::getDocumentId)
        fun remove(volume: ManualVolume, maxBytes: Long): Boolean {
            val current = listed[volume.id]?.singleOrNull() ?: return false
            if (current.name != volume.name || current.size !in 0L..maxBytes) return false
            val uri = doc(tree, volume.id)
            return runCatching {
                val input = resolver.openInputStream(uri) ?: return@runCatching false
                input.use { output -> volume.source.inputStream().use { source ->
                    BackupStreamCopy.matchesPrefix(output, source, current.size)
                } } &&
                    DocumentsContract.deleteDocument(resolver, uri)
            }.getOrDefault(false)
        }
        if (finalId != null) {
            val ownedFinal = volumes.singleOrNull { it.id == finalId } ?: return 0
            if (!remove(ownedFinal, ownedFinal.source.length() - 1)) return 0
        }
        return (if (finalId == null) 0 else 1) + volumes.asReversed().count { volume ->
            volume.id != finalId && remove(volume, volume.source.length())
        }
    }

    internal fun clearVerifiedCheckpoint(context: Context, setId: String) {
        prefs(context).edit().remove(PARTS + setId).commit()
    }

    internal suspend fun trimVerifiedSet(context: Context, tree: Uri, setId: String, check: () -> Unit): Int = try {
        BackupRetention.postTrim(context, tree, setId, check)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The set is already verified. A later automatic backup can revisit retention.
        0
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    internal fun completedPartCount(context: Context, setId: String): Int = runCatching {
        JSONObject(prefs(context).getString(PARTS + setId, "{}")!!).optJSONArray("parts")?.length() ?: 0
    }.getOrDefault(0)

    private fun ledger(context: Context): JSONArray {
        val text = prefs(context).getString(LEDGER, "[]")!!
        // A malformed ledger is never interpreted as ownership of any external file.
        return runCatching { JSONArray(text) }.getOrDefault(JSONArray())
    }
    fun knownSetNames(context: Context, tree: Uri?): List<String> {
        if (tree == null) return emptyList()
        return runCatching {
            val sets = ledger(context)
            (0 until sets.length()).map { sets.getJSONObject(it) }.filter { it.optBoolean("automatic") && it.optBoolean("complete") && it.optString("tree") == tree.toString() }
                .sortedByDescending { it.optLong("at") }.map { BackupNames.fileName(it.getLong("at"), true) }
        }.getOrDefault(emptyList())
    }
}
