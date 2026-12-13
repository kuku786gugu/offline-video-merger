package com.offline.videomerger

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

object PathResolver {
    fun resolveRealPath(context: Context, uri: Uri): String? {
        try {
            if ("file".equals(uri.scheme, ignoreCase = true)) {
                return uri.path?.takeIf { File(it).canRead() }
            }
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val docId = DocumentsContract.getDocumentId(uri)
                when (uri.authority) {
                    "com.android.externalstorage.documents" -> {
                        val parts = docId.split(":")
                        if (parts.size >= 2) {
                            val type = parts[0]
                            val rel = parts.drop(1).joinToString(":")
                            val candidate = if ("primary".equals(type, ignoreCase = true)) {
                                "${Environment.getExternalStorageDirectory()}/$rel"
                            } else {
                                "/storage/$type/$rel"
                            }
                            if (File(candidate).canRead()) return candidate
                        }
                    }

                    "com.android.providers.media.documents" -> {
                        val parts = docId.split(":")
                        if (parts.size >= 2) {
                            val id = parts[1].toLongOrNull()
                            if (id != null) {
                                val contentUri = ContentUris.withAppendedId(
                                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                                    id
                                )
                                queryDataColumn(context, contentUri)?.let {
                                    if (File(it).canRead()) return it
                                }
                            }
                        }
                    }

                    "com.android.providers.downloads.documents" -> {
                        if (docId.startsWith("raw:")) {
                            val raw = docId.removePrefix("raw:")
                            if (File(raw).canRead()) return raw
                        }
                        if (docId.startsWith("msf:")) {
                            val id = docId.removePrefix("msf:").toLongOrNull()
                            if (id != null) {
                                val contentUri = ContentUris.withAppendedId(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                    id
                                )
                                queryDataColumn(context, contentUri)?.let {
                                    if (File(it).canRead()) return it
                                }
                            }
                        }
                    }
                }
            }
            queryDataColumn(context, uri)?.let {
                if (File(it).canRead()) return it
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun queryDataColumn(context: Context, uri: Uri): String? {
        val projection = arrayOf(MediaStore.MediaColumns.DATA)
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return null
    }
}
