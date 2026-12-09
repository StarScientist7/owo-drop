package com.owo.drop

// Where caught files land: photos in Pictures/OWO DROP, videos in Movies/OWO DROP,
// music in Music/OWO DROP, everything else in Download/OWO DROP. No "all files" permission needed.
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.OutputStream

object Saver {
    fun mimeOf(name: String, given: String? = null): String {
        if (!given.isNullOrBlank() && given != "application/octet-stream") return given
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
    fun clean(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifBlank { "file" }.take(150)

    fun open(c: Context, rawName: String, mime0: String?, folder: String = "OWO DROP"): Triple<Uri, OutputStream, String> {
        val name = clean(rawName)
        val mime = mimeOf(name, mime0)
        val (coll, dir) = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
        }
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$folder")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val u = c.contentResolver.insert(coll, v) ?: throw IllegalStateException("phone storage said no")
        val o = c.contentResolver.openOutputStream(u) ?: throw IllegalStateException("phone storage said no")
        return Triple(u, o, mime)
    }
    fun finish(c: Context, u: Uri) { c.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
    fun drop(c: Context, u: Uri) { try { c.contentResolver.delete(u, null, null) } catch (_: Exception) {} }
}
