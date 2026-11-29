package com.yanjiyu.terminalspike.localarch.control

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Base64
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import kotlinx.serialization.json.*

/** Only local storage trees explicitly shared with Arch through the system picker. */
internal class PhoneFiles(context: Context) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences("arch-phone-folders", Context.MODE_PRIVATE)
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Synchronized
    fun folders(): List<Uri> {
        val live = resolver.persistedUriPermissions.filter { it.isReadPermission && it.isWritePermission }.map { it.uri }
        return live.filter { preferences.contains(it.toString()) }.sortedBy { it.toString() }
    }

    @Synchronized
    fun grant(tree: Uri) {
        require(tree.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(tree))
        resolver.takePersistableUriPermission(tree, flags)
        preferences.edit().putBoolean(tree.toString(), true).apply()
    }

    @Synchronized
    fun revoke(tree: Uri) {
        resolver.releasePersistableUriPermission(tree, flags)
        preferences.edit().remove(tree.toString()).apply()
    }

    fun handle(method: String, params: JsonObject): JsonElement {
        val trees = folders()
        if (method == "files.folders") {
            params.requireFields()
            return JsonArray(trees.map { JsonPrimitive(DocumentsContract.getTreeDocumentId(it)) })
        }
        val root = params.string("folder")
        val tree = trees.singleOrNull { DocumentsContract.getTreeDocumentId(it) == root }
            ?: throw ControlFailure("FOLDER_REQUIRED", "Choose a local folder in Settings > Local Arch Linux.")
        val id = params["id"]?.let { params.string("id") } ?: root
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        // ExternalStorageProvider also enforces tree membership on every resolver operation.
        val prefix = if (root.endsWith(':')) root else "$root/"
        require(id == root || (id.startsWith(prefix) &&
            id.removePrefix(prefix).split('/').all { it.isNotEmpty() && it != "." && it != ".." }))
        return when (method) {
            "files.list" -> {
                params.requireFields("folder", "id", "offset")
                val offset = params["offset"]?.let { params.int("offset") } ?: 0
                require(offset >= 0)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
                resolver.query(children, columns, null, null, null)?.use { cursor ->
                    val entries = buildJsonArray {
                        if (cursor.moveToPosition(offset)) {
                            do {
                                add(buildJsonObject {
                                    put("id", cursor.getString(0))
                                    put("name", cursor.getString(1))
                                    put("type", cursor.getString(2))
                                    put("bytes", if (cursor.isNull(3)) JsonNull else JsonPrimitive(cursor.getLong(3)))
                                    put("modified", cursor.getLong(4))
                                })
                            } while (cursor.position - offset < 127 && cursor.moveToNext())
                        }
                    }
                    buildJsonObject {
                        put("entries", entries)
                        if (offset.toLong() + entries.size < cursor.count) put("nextOffset", offset + entries.size)
                    }
                } ?: error("Folder unavailable")
            }
            "files.read" -> {
                params.requireFields("folder", "id", "offset")
                val offset = params.long("offset")
                require(id != root && offset >= 0)
                val buffer = ByteArray(192 * 1024)
                val descriptor = checkNotNull(resolver.openFileDescriptor(uri, "r"))
                AutoCloseInputStream(descriptor).use { input ->
                    input.channel.position(offset)
                    val size = input.read(buffer).coerceAtLeast(0)
                    buildJsonObject {
                        put("base64", Base64.encodeToString(buffer, 0, size, Base64.NO_WRAP))
                        put("bytes", size)
                    }
                }
            }
            "files.delete" -> {
                params.requireFields("folder", "id", "bytes", "modified")
                val bytes = params.long("bytes")
                val modified = params.long("modified")
                require(id != root)
                resolver.query(uri, columns, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst() || cursor.getString(2) == Document.MIME_TYPE_DIR ||
                        cursor.isNull(3) || cursor.getLong(3) != bytes || cursor.getLong(4) != modified)
                        throw ControlFailure("FILE_CHANGED", "List the folder again and select a current file.")
                } ?: error("File unavailable")
                check(DocumentsContract.deleteDocument(resolver, uri))
                JsonPrimitive(true)
            }
            else -> throw ControlFailure("UNKNOWN_METHOD", "Unsupported files command.")
        }
    }

    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
}
