package io.github.hansffu.goblins.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.sync.IMAGE_LIMIT
import io.github.hansffu.goblins.sync.TerminalTarget
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.muted
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private val imageReads = Semaphore(2)

internal fun sandboxPath(raw: String): String? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.scheme != null && uri.scheme != "file" || uri.rawAuthority != null || raw.startsWith("//") ||
        uri.query != null || uri.fragment != null) return null
    return uri.path?.takeIf { it.isNotBlank() && it.length <= 4096 && safeLine(it) == it && !it.startsWith("//") }
}

private suspend fun TerminalTarget.readImage(path: String): ByteArray = withTimeout(12_000) {
    runInterruptible {
        val channel = openImage()
        try {
            channel.output.write((path + "\n").encodeToByteArray())
            channel.output.flush()
            channel.output.close()
            channel.input.readNBytes(IMAGE_LIMIT + 1)
        } finally {
            channel.abort()
        }
    }
}

private fun webImage(uri: URI): ByteArray {
    val connection = uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 6000
        connection.readTimeout = 6000
        require(connection.responseCode == 200 && connection.contentLengthLong <= IMAGE_LIMIT)
        return connection.inputStream.use { it.readNBytes(IMAGE_LIMIT + 1) }
    } finally {
        connection.disconnect()
    }
}

internal fun decodeImage(data: ByteArray): ImageBitmap? {
    if (data.size !in 1..IMAGE_LIMIT) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outMimeType !in setOf("image/png", "image/jpeg", "image/webp") ||
        options.outWidth !in 1..4096 || options.outHeight !in 1..4096 ||
        options.outWidth * options.outHeight > 8_000_000) return null
    options.inJustDecodeBounds = false
    if (options.outWidth * options.outHeight > 2_000_000) options.inSampleSize = 2
    return BitmapFactory.decodeByteArray(data, 0, data.size, options)?.asImageBitmap()
}

@Composable
internal fun ChatImage(label: String, raw: String, target: TerminalTarget?, expand: (Inspection) -> Unit) {
    ChatImage(label, raw, target, expand, Modifier.fillMaxWidth().heightIn(max = 300.dp).aspectRatio(16f / 9f))
}

@Composable
internal fun ChatImage(label: String, raw: String, target: TerminalTarget?, expand: (Inspection) -> Unit, modifier: Modifier) {
    val web = webAddress(raw)
    val path = sandboxPath(raw)
    var allowed by remember(raw) { mutableStateOf(false) }
    if (web != null && !allowed) {
        TextButton({ allowed = true }) { Text("Load image from ${web.host}") }
        return
    }
    var image by remember(raw) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(raw) { mutableStateOf(false) }
    LaunchedEffect(raw, if (web == null) target else null, allowed) {
        if (image != null || web == null && (target == null || path == null)) return@LaunchedEffect
        loading = true
        image = try {
            withContext(Dispatchers.IO) {
                imageReads.withPermit {
                    decodeImage(if (web != null) webImage(web) else target!!.readImage(path!!))
                }
            }
        } catch (_: Exception) {
            ensureActive()
            null
        }
        loading = false
    }
    // Keep the surrounding Markdown at the same position during loading,
    // including when a lazy row is composed again on the way back up.
    Box(modifier,
        contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap == null) Label(if (loading) "Loading image…" else "Image unavailable · $label", muted)
        else Image(bitmap, plain(label), Modifier.fillMaxSize()
            .clickable { expand(Inspection("Image", bitmap = bitmap)) })
    }
}
