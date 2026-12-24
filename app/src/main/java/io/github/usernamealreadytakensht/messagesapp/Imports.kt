package io.github.usernamealreadytakensht.messagesapp

import android.graphics.pdf.PdfRenderer
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Reads what the user chose among what the phone already holds, to send it.
 *
 * A picture is written again from its pixels alone, like one taken in the app: the place, the
 * phone and the time a camera notes beside them are left behind. A film is copied and then
 * cleaned by [Film]. Any other file cannot be cleaned by something that does not know what it
 * is made of: it is sent as it is, and the user is told so before it leaves.
 */
internal object Imports {
    /** What the phone says of something chosen: what it is called and how many bytes it is, if known. */
    data class Described(val name: String, val size: Long?)

    /** A picture ready to be sent: its bytes, and how wide and high it is. */
    class Still(val jpeg: ByteArray, val width: Int, val height: Int)

    fun describe(context: Context, uri: Uri): Described {
        var name = ""
        var size: Long? = null
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
                if (row.moveToFirst()) {
                    row.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !row.isNull(it) }?.let { name = row.getString(it) }
                    row.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !row.isNull(it) }?.let { size = row.getLong(it) }
                }
            }
        } catch (_: RuntimeException) {
            // Whoever holds the file would not say: it goes without a name.
        }
        return Described(Attachment.cleanName(name), size)
    }

    /** What sort of thing [uri] leads to, as the phone has it: "image/jpeg", "video/mp4"… or empty. */
    fun type(context: Context, uri: Uri): String = try {
        context.contentResolver.getType(uri).orEmpty()
    } catch (_: RuntimeException) {
        ""
    }

    /**
     * The picture at [uri] the right way up, no larger than one taken in the app, and written
     * again from its pixels; null if it cannot be read as a picture. One that moves is sent
     * as its first picture, one that is see-through on white.
     */
    fun picture(context: Context, uri: Uri): Still? = try {
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            // In memory the app can read, to draw and write it again.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > MAX_PICTURE_SIDE) {
                val scale = MAX_PICTURE_SIDE.toFloat() / largest
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
        val bitmap = if (decoded.hasAlpha()) {
            createBitmap(decoded.width, decoded.height).also {
                Canvas(it).apply { drawColor(Color.WHITE) }.drawBitmap(decoded, 0f, 0f, null)
            }
        } else {
            decoded
        }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, PICTURE_QUALITY, it) }.toByteArray()
        Still(jpeg, bitmap.width, bitmap.height)
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    /** The first page of a PDF, on white. */
    private fun firstPage(context: Context, uri: Uri): Bitmap? =
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            PdfRenderer(descriptor).use { pdf ->
                if (pdf.pageCount == 0) return null
                pdf.openPage(0).use { page ->
                    val scale = PREVIEW_SIDE.toFloat() / maxOf(page.width, page.height, 1)
                    val bitmap = createBitmap(
                        (page.width * scale).roundToInt().coerceAtLeast(1),
                        (page.height * scale).roundToInt().coerceAtLeast(1),
                    )
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }

    /** Whether [preview] has something to show for what is of this [type]. */
    fun hasPreview(type: String): Boolean = type.startsWith("image/") || type.startsWith("video/") || type == "application/pdf"

    /**
     * What was chosen, small, to show it once more before it leaves: the picture, the start of
     * the film, or the first page.
     */
    fun preview(context: Context, uri: Uri): Bitmap? = try {
        if (type(context, uri) == "application/pdf") {
            firstPage(context, uri)
        } else if (type(context, uri).startsWith("video/")) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PREVIEW_SIDE, PREVIEW_SIDE)
            } finally {
                retriever.release()
            }
        } else {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val largest = maxOf(info.size.width, info.size.height)
                if (largest > PREVIEW_SIDE) {
                    val scale = PREVIEW_SIDE.toFloat() / largest
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    /**
     * Copies what [uri] leads to into [to]. False, with nothing useful in [to], if it is larger
     * than [maxBytes].
     */
    @Throws(IOException::class)
    fun copy(context: Context, uri: Uri, to: File, maxBytes: Long): Boolean {
        val source = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: RuntimeException) {
            throw IOException("It cannot be opened", e)
        } ?: throw IOException("It cannot be opened")
        source.use { input ->
            to.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return false
                    output.write(buffer, 0, read)
                }
            }
        }
        return true
    }

    /** How long the film in [file] lasts, or zero if it does not say. */
    fun durationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        } catch (_: RuntimeException) {
            0
        } finally {
            try {
                retriever.release()
            } catch (_: IOException) {
            }
        }
    }

    /** As for a picture taken in the app, see the camera. */
    private const val MAX_PICTURE_SIDE = 1600
    private const val PICTURE_QUALITY = 82
    private const val PREVIEW_SIDE = 640
}
