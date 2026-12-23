package com.zsz.studyassistant.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class ConversationDocument(val sha256: String, val name: String, val size: Long,
    val pages: List<Int>? = null, val sheets: List<String>? = null) {
    /** The original remains the storage identity; each selection has an independent upload cache. */
    val requestKey: String get() = if (pages == null) sha256 else MessageDigest.getInstance("SHA-256")
        .digest(("pdf-pages-v1:$sha256:" + pages.sorted().joinToString(",")).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal val DOCUMENT_EXTENSIONS = setOf("pdf", "doc", "docx", "ppt", "pptx", "txt", "md", "markdown", "csv", "xlsx")

class DocumentProblem(val messageKey: String, internal val uploadRejected: Boolean = false) : IOException(messageKey)

fun validateDocument(document: ConversationDocument) {
    require(document.sha256.matches(Regex("[0-9a-f]{64}")))
    require(document.size in 1..DocumentStore.MAX_BYTES)
    require(document.name.length in 1..200 && document.name.none { it == '/' || it == '\\' || it.code < 32 })
    val extension = document.name.substringAfterLast('.', "").lowercase()
    require(extension in DOCUMENT_EXTENSIONS)
    document.pages?.let { require(extension == "pdf" && it.isNotEmpty() && it.size <= 1000 && it.distinct().size == it.size && it.all { page -> page in 0..999 }) }
    document.sheets?.let { require(extension == "xlsx" && it.isNotEmpty() && it.size <= 256 && it.distinct().size == it.size && it.all { name -> name.isNotBlank() && name.length <= 128 }) }
}

/** Immutable originals, addressed by content hash. Remote file IDs never replace these files. */
class DocumentStore(context: Context) {
    internal val context = context.applicationContext
    val directory = File(context.filesDir, "ai-documents")
    internal val referenceCache = DocumentReferenceCache(File(context.noBackupFilesDir, "ai-document-references-v1/state.json"))
    internal val imageReferences = File(context.noBackupFilesDir, "ai-image-references-v1/state.json")
    internal val textCache = DocumentTextCache()
    private val resolver = context.applicationContext.contentResolver

    suspend fun importUri(uri: Uri): ConversationDocument {
        val context = currentCoroutineContext()
        var displayName: String? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) displayName = it.getString(index)
                val length = it.getColumnIndex(OpenableColumns.SIZE)
                if (length >= 0 && !it.isNull(length) && it.getLong(length) > MAX_BYTES) throw DocumentProblem("document.tooLarge")
            }
        }
        val name = displayName?.substringAfterLast('/')?.substringAfterLast('\\')?.filter { it.code >= 32 }
            ?.takeIf { it.length in 1..200 } ?: throw DocumentProblem("document.invalid")
        if (name.substringAfterLast('.', "").lowercase() !in DOCUMENT_EXTENSIONS) throw DocumentProblem("document.invalid")
        val temp = createTemp("import-")
        try {
            val (size, sha) = resolver.openInputStream(uri)?.use { input ->
                copyAndHash(input, temp, MAX_BYTES, "document.tooLarge") { context.ensureActive() }
            } ?: throw DocumentProblem("document.readFailed")
            if (size == 0L) throw DocumentProblem("document.invalid")
            val document = ConversationDocument(sha, name, size)
            validateDocument(document)
            publishVerifiedTemp(temp, document) { context.ensureActive() }
            return document
        } finally { temp.delete() }
    }

    fun file(document: ConversationDocument): File = withOriginalsLock {
        validateDocument(document)
        val file = File(directory, document.sha256)
        if (!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length() != document.size) throw DocumentProblem("document.missing")
        if (!file.setLastModified(System.currentTimeMillis())) throw DocumentProblem("document.readFailed")
        file
    }

    /** Local source navigation must verify content, not merely a matching name or byte length. */
    internal fun verifiedFile(document: ConversationDocument, check: () -> Unit = {}): File = withOriginalsLock {
        file(document).also {
            if (hash(it, check) != document.sha256) throw DocumentProblem("document.damaged")
        }
    }

    fun install(source: File, document: ConversationDocument, check: () -> Unit = {}): File =
        install(source, document, repairDamaged = false, check = check)

    /** Only verified backup content can repair an existing, damaged private original. */
    internal fun restoreOriginal(source: File, document: ConversationDocument, check: () -> Unit): File =
        install(source, document, repairDamaged = true, check = check)

    private fun install(source: File, document: ConversationDocument, repairDamaged: Boolean, check: () -> Unit): File {
        validateDocument(document)
        if (!Files.isRegularFile(source.toPath(), NOFOLLOW_LINKS) || source.length() != document.size)
            throw DocumentProblem("document.damaged")
        val temp = createTemp("install-")
        try {
            // An existing original needs no second full-size staging file, even on a nearly full disk.
            val existing = withOriginalsLock {
                verifiedExistingOriginal(File(directory, document.sha256), document, check, repairDamaged)
            }
            if (existing != null) {
                if (hash(source, check) != document.sha256) throw DocumentProblem("document.damaged")
                return existing
            }
            val (size, sha) = source.inputStream().use { input ->
                copyAndHash(input, temp, document.size, "document.damaged", check)
            }
            if (size != document.size || sha != document.sha256) throw DocumentProblem("document.damaged")
            return publishVerifiedTemp(temp, document, repairDamaged, check)
        } finally { temp.delete() }
    }

    private fun copyAndHash(input: InputStream, temp: File, limit: Long, tooLarge: String,
        check: () -> Unit): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        temp.outputStream().use { output ->
            val buffer = ByteArray(65536)
            while (true) {
                check()
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                if (size > limit) throw DocumentProblem(tooLarge)
                output.write(buffer, 0, count)
                digest.update(buffer, 0, count)
            }
            output.fd.sync()
        }
        return size to digest.digest().hex()
    }

    private fun publishVerifiedTemp(temp: File, document: ConversationDocument,
        repairDamaged: Boolean = false, check: () -> Unit): File = withOriginalsLock {
        check()
        val target = File(directory, document.sha256)
        if (verifiedExistingOriginal(target, document, check, repairDamaged) == null) {
            check()
            if (repairDamaged) Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
        }
        target
    }

    private fun verifiedExistingOriginal(target: File, document: ConversationDocument, check: () -> Unit,
        repairDamaged: Boolean): File? {
        if (!Files.exists(target.toPath(), NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(target.toPath(), NOFOLLOW_LINKS)) throw DocumentProblem("document.damaged")
        if (target.length() != document.size || hash(target, check) != document.sha256) {
            if (repairDamaged) return null
            throw DocumentProblem("document.damaged")
        }
        if (!target.setLastModified(System.currentTimeMillis())) throw DocumentProblem("document.readFailed")
        return target
    }

    private fun createTemp(prefix: String): File = withOriginalsLock {
        if (Files.isSymbolicLink(directory.toPath()) || (!directory.isDirectory && !directory.mkdirs())) throw IOException("Cannot create document storage")
        recoverInterruptedWrites(directory)
        File.createTempFile(prefix, ".tmp", directory)
    }

    internal val selectionDirectory = File(context.cacheDir, "document-selections")

    companion object {
        private val originalsLock = Any()
        internal fun <T> withOriginalsLock(block: () -> T): T = synchronized(originalsLock) { block() }
        private val recoveredDirectories = mutableSetOf<File>()
        private val tempName = Regex("""(?:import|install)-[0-9]+\.tmp""")

        // This single-process store recovers once, under the same lock as the first temp creation.
        internal fun recoverInterruptedWrites(directory: File): Unit = withOriginalsLock {
            if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return@withOriginalsLock
            val originalDirectory = directory.canonicalFile
            if (originalDirectory in recoveredDirectories) return@withOriginalsLock
            Files.newDirectoryStream(originalDirectory.toPath()).use { paths ->
                for (path in paths) {
                    if (tempName.matches(path.fileName.toString()) && Files.isRegularFile(path, NOFOLLOW_LINKS))
                        Files.delete(path)
                }
            }
            recoveredDirectories.add(originalDirectory)
        }
        const val MAX_BYTES = 100L * 1024 * 1024
        fun validateDocument(document: ConversationDocument) = com.zsz.studyassistant.data.validateDocument(document)
        fun hash(file: File, check: () -> Unit = {}): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) { check(); val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            return digest.digest().hex()
        }
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    }
}

/** Private persistent remote references; originals and conversation metadata remain unchanged. */
internal object ConversationDocumentUploads {
    private val lock = Mutex()
    private data class Upload(val document: ConversationDocument, val file: File, val originalVerified: Boolean)

    suspend fun prepare(messages: List<DeepSeekMessage>, store: DocumentStore, key: String,
        onProgress: (suspend (String) -> Unit)?, preflight: (List<DeepSeekMessage>, Int) -> Unit): List<DeepSeekMessage> = lock.withLock {
        val count = messages.sumOf { it.localDocuments.size }
        if (count > 20) throw DocumentProblem("document.tooMany")
        onProgress?.invoke("document.preparing")
        val scope = aiAccountScope(key)
        val purpose = DocumentRecognition.TEXT_AND_FIGURES
        var extractedCharacters = 0L
        val prepared = messages.map { message ->
            if (message.localDocuments.isEmpty()) return@map message to emptyList<Upload>()
            require(message.role == "user")
            val uploads = mutableListOf<Upload>()
            val textParts = mutableListOf<String>()
            for (document in message.localDocuments) {
                val coroutine = currentCoroutineContext()
                coroutine.ensureActive()
                validateDocument(document)
                val file = store.file(document)
                if (LocalDocumentText.supports(document.name)) {
                    if (DocumentStore.hash(file) { coroutine.ensureActive() } != document.sha256) throw DocumentProblem("document.damaged")
                    val text = store.textCache.get(document) {
                        LocalDocumentText.read(file, document.name, document.sheets) { coroutine.ensureActive() }
                    }
                    textParts += "[Attached document: ${document.name}]\n$text\n[End of attached document]"
                    extractedCharacters += textParts.last().length
                    if (extractedCharacters > LocalDocumentText.MAX_TEXT_CHARS) throw DocumentProblem("document.textTooLarge")
                    continue
                }
                val cached = store.referenceCache.find(scope, document.requestKey, purpose.wireValue,
                    System.currentTimeMillis() / 1000)
                if (cached == null) {
                    if (DocumentStore.hash(file) { coroutine.ensureActive() } != document.sha256) throw DocumentProblem("document.damaged")
                    document.pages?.let { pages ->
                        if (pages.max() >= PdfDocumentSelection.pageCount(file)) throw DocumentProblem("document.invalidSelection")
                    }
                }
                uploads += Upload(document, file, originalVerified = cached == null)
            }
            val content = if (textParts.isEmpty()) message.content else {
                val existing = (message.content as? JsonArray)?.toList() ?: listOf(buildJsonObject {
                    put("type", "text"); put("text", (message.content as? JsonPrimitive)?.content.orEmpty())
                })
                JsonArray(existing + textParts.map { text -> buildJsonObject { put("type", "text"); put("text", text) } })
            }
            message.copy(content = content, localDocuments = emptyList()) to uploads
        }
        preflight(prepared.map { it.first }, prepared.sumOf { it.second.size })
        suspend fun resolve(upload: Upload): RemoteAiFile {
            val (document, file, originalVerified) = upload
            val coroutine = currentCoroutineContext()
            coroutine.ensureActive()
            val cacheKey = document.requestKey
            store.referenceCache.find(scope, cacheKey, purpose.wireValue, System.currentTimeMillis() / 1000)?.let { return it }
            if (!originalVerified && DocumentStore.hash(file) { coroutine.ensureActive() } != document.sha256)
                throw DocumentProblem("document.damaged")
            var selected: File? = null
            try {
                val uploadFile = if (document.pages != null) {
                    require(store.selectionDirectory.isDirectory || store.selectionDirectory.mkdirs())
                    File.createTempFile("selected-", ".pdf", store.selectionDirectory).also {
                        selected = it
                        PdfDocumentSelection.writeSelected(store.context, file, document.pages, it) { coroutine.ensureActive() }
                    }
                } else file
                coroutine.ensureActive()
                onProgress?.invoke("document.uploading")
                // Keep the uncertainty marker for paid requests with an ambiguous outcome.
                store.referenceCache.begin(scope, cacheKey, purpose.wireValue, System.currentTimeMillis() / 1000)
                val remote = try {
                    AiFileSession(ApiClient.files, ApiClient.ocr, key)
                        .uploadDocument(uploadFile, purpose = purpose, filename = document.name)
                } catch (failure: DocumentProblem) {
                    if (failure.uploadRejected) store.referenceCache.invalidate(scope, setOf(cacheKey),
                        System.currentTimeMillis() / 1000)
                    throw failure
                }
                store.referenceCache.complete(scope, cacheKey, purpose.wireValue, remote, System.currentTimeMillis() / 1000)
                coroutine.ensureActive()
                return remote
            } finally { selected?.delete() }
        }
        // Keep each upload's existing call timeout and limit the full remote preparation phase.
        withTimeoutOrNull(8 * 60_000L) {
            prepared.map { (message, uploads) ->
                val references = uploads.map { resolve(it) }
                attachDocuments(listOf(message), references, key).single()
            }
        } ?: throw DocumentProblem("document.preparationTimeout")
    }

    suspend fun invalidate(messages: List<DeepSeekMessage>, key: String, store: DocumentStore) = lock.withLock {
        store.referenceCache.invalidate(aiAccountScope(key), messages.flatMap { it.localDocuments }.map { it.requestKey }.toSet(),
            System.currentTimeMillis() / 1000)
    }

    suspend fun clear(store: DocumentStore) = lock.withLock {
        store.textCache.clear()
        store.referenceCache.clear()
        AiImageUploads.cache.clear(store.imageReferences)
    }
}
