package io.github.hansffu.goblins.chat

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.hansffu.goblins.sync.IMAGE_LIMIT
import io.github.hansffu.goblins.sync.UPLOAD_LIMIT
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.roundToInt

internal class FileTooLarge : IOException()

internal fun InputStream.readAttachment(): ByteArray =
    readNBytes(UPLOAD_LIMIT + 1).also { if (it.size > UPLOAD_LIMIT) throw FileTooLarge() }

internal fun ContentResolver.prepare(uri: Uri, photo: Boolean): PreparedFile {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val type = getType(uri).orEmpty().lowercase()
    if (photo || type.startsWith("image/") && ImageDecoder.isMimeTypeSupported(type)) {
        // ImageDecoder honors EXIF rotation and decodes HEIC at the requested size.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, uri)) { decoder, info, _ ->
            val size = info.size
            val scale = minOf(1.0, 1920.0 / maxOf(size.width, size.height))
            decoder.setTargetSize(maxOf(1, (size.width * scale).roundToInt()),
                maxOf(1, (size.height * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val output = ByteArrayOutputStream()
        var extension = "png"
        if (type == "image/png" || bitmap.hasAlpha()) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        if (output.size() !in 1..IMAGE_LIMIT) {
            output.reset()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output))
            extension = "jpg"
        }
        check(output.size() in 1..IMAGE_LIMIT)
        val scale = minOf(1f, 256f / maxOf(bitmap.width, bitmap.height))
        val thumbnail = Bitmap.createScaledBitmap(bitmap, maxOf(1, (bitmap.width * scale).roundToInt()),
            maxOf(1, (bitmap.height * scale).roundToInt()), true)
        if (thumbnail !== bitmap) bitmap.recycle()
        return PreparedFile(output.toByteArray(), extension, thumbnail.asImageBitmap())
    }
    val name = runCatching {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.lowercase()
        ?.takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "bin"
    return PreparedFile(checkNotNull(openInputStream(uri)).use { it.readAttachment() }, extension, name = name)
}
