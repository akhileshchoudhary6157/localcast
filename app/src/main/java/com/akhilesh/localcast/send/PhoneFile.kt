package com.akhilesh.localcast.send

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.akhilesh.localcast.core.MediaFile
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** A video or other file the person picked. Read straight from where it is, never copied. */
class PhoneFile private constructor(
    private val context: Context,
    val uri: Uri,
    override val title: String,
    override val mime: String,
    override val size: Long,
) : MediaFile {

    val isVideo: Boolean get() = mime.startsWith("video/")

    override fun open(offset: Long): InputStream {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException()
        val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        if (offset == 0L) return stream
        try {
            stream.channel.position(offset)
        } catch (e: IOException) {
            // Not a real file (some cloud apps hand over a pipe), so read up to the right place.
            var left = offset
            val buffer = ByteArray(64 * 1024)
            while (left > 0) {
                val n = stream.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) {
                    stream.close()
                    throw EOFException()
                }
                left -= n
            }
        }
        return stream
    }

    companion object {
        /** Blocks. Throws if the file can't be read. */
        fun from(context: Context, uri: Uri): PhoneFile {
            val resolver = context.contentResolver
            var name: String? = null
            var size = -1L
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(0)
                    if (!it.isNull(1)) size = it.getLong(1)
                }
            }
            val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException()
            descriptor.use { if (it.statSize >= 0) size = it.statSize }
            return PhoneFile(
                context.applicationContext, uri,
                title = name ?: uri.lastPathSegment ?: "File",
                mime = resolver.getType(uri) ?: "application/octet-stream",
                size = size,
            )
        }
    }
}
