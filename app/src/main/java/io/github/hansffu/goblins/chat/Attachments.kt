package io.github.hansffu.goblins.chat

import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.content.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.hansffu.goblins.conversation.MessageComposer
import io.github.hansffu.goblins.sync.TerminalTarget
import io.github.hansffu.goblins.ui.components.Label
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.theme.*
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatComposer(name: String, session: ChatSession) {
    val app = LocalContext.current.applicationContext
    val draft = session.draft
    val online = session.screen.online
    val sending = "submit" in session.screen.actions
    fun attach(uri: Uri, photo: Boolean, file: File? = null) {
        session.pickerError = null
        session.add(Attachment(if (photo) "Photo" else "File", file) { app.contentResolver.prepare(uri, photo) })
    }
    val photos = rememberLauncherForActivityResult(PickMultipleVisualMedia()) { result ->
        if (session.finishPicker()) result.forEach { attach(it, true) }
    }
    val files = rememberLauncherForActivityResult(OpenMultipleDocuments()) { result ->
        if (session.finishPicker()) result.forEach { attach(it, false) }
    }
    val camera = rememberLauncherForActivityResult(TakePicture()) { saved ->
        val file = session.camera
        if (session.finishPicker() && saved && file != null) attach(app.cameraUri(file), true, file)
        else file?.delete()
    }
    var menu by remember { mutableStateOf(false) }
    fun pick(action: () -> Unit) {
        menu = false
        session.startPicker()
        try {
            action()
        } catch (_: Exception) {
            session.camera?.delete()
            session.finishPicker()
            session.pickerError = "Couldn’t open the picker."
        }
    }

    session.pickerError?.let { Label(it, amber, modifier = Modifier.padding(horizontal = 12.dp)) }
    if (draft.files.isNotEmpty()) {
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
            items(draft.files) { item ->
                AttachmentTile(item, session.target, !sending, { session.upload(item) }, { draft.remove(item) })
            }
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    MessageComposer(session.screen.enabled && draft.ready, { session.viewer?.submit() }) { field, lines ->
        Row(field.border(if (focused) 2.dp else 1.dp, if (focused) lime else palette.outline, RoundedCornerShape(4.dp))
            .padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton({ menu = true }, enabled = online && !sending) {
                    Icon(Icons.Default.Add, "Attach", tint = if (online && !sending) lime else muted)
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Photos") }, { pick {
                        photos.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                    } })
                    DropdownMenuItem({ Text("Camera") }, { pick {
                        val dir = File(app.cacheDir, "chat-camera").apply { mkdirs() }
                        val file = File.createTempFile("capture-", ".jpg", dir)
                        session.startPicker(file)
                        camera.launch(app.cameraUri(file))
                    } })
                    DropdownMenuItem({ Text("Files") }, { pick { files.launch(arrayOf("*/*")) } })
                    DropdownMenuItem({ Text("Paste image") }, {
                        menu = false
                        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
                        val uris = if (clip?.description?.hasMimeType("image/*") == true)
                            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else emptyList()
                        if (uris.isEmpty()) session.pickerError = "No image on the clipboard."
                        else uris.forEach { attach(it, true) }
                    })
                }
            }
            BasicTextField(session.composer, Modifier.weight(1f).padding(vertical = 16.dp)
                .contentReceiver { content ->
                    if (!content.hasMediaType(MediaType.Image)) content
                    else content.consume { item ->
                        val uri = item.uri ?: return@consume false
                        attach(uri, true)
                        true
                    }
                }, interactionSource = interaction, inputTransformation = draft.trackFiles,
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = lines),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.onSurface),
                cursorBrush = SolidColor(lime), decorator = { inner ->
                    Box {
                        if (session.input.isEmpty()) Label("Message $name", muted)
                        inner()
                    }
                })
        }
    }
}

private fun android.content.Context.cameraUri(file: File): Uri =
    FileProvider.getUriForFile(this, "$packageName.chat-camera", file)

@Composable
private fun AttachmentTile(item: Attachment, target: TerminalTarget?, editable: Boolean,
                           retry: () -> Unit, remove: () -> Unit) {
    val failure = item.error
    val preview = item.preview
    val path = item.path
    Box(Modifier.size(width = if (failure != null) 124.dp else 92.dp, height = 88.dp)) {
        Box(Modifier.padding(8.dp).fillMaxSize().clip(RoundedCornerShape(10.dp)).background(raised),
            contentAlignment = Alignment.Center) {
            when {
                failure != null -> Column(Modifier.fillMaxSize().clickable(enabled = target != null, onClick = retry),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Label(failure, amber, 12)
                    Label("Retry", lime, 13)
                }
                preview != null -> Image(preview, plain(item.label), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                path?.isPhotoPath() == true -> Thumbnail(path, target) {}
                else -> Text(plain(item.label), Modifier.padding(5.dp), maxLines = 2, style = MaterialTheme.typography.labelMedium)
            }
            if (path == null && failure == null) {
                val bar = Modifier.align(Alignment.BottomCenter).padding(6.dp).fillMaxWidth()
                if (item.progress == 0f) LinearProgressIndicator(bar)
                else LinearProgressIndicator({ item.progress }, bar)
            }
        }
        IconButton(remove, Modifier.align(Alignment.TopEnd).size(36.dp), enabled = editable) {
            Icon(Icons.Default.Close, "Remove ${plain(item.label)}",
                Modifier.background(palette.outline, RoundedCornerShape(16.dp)).padding(3.dp).size(17.dp))
        }
    }
}

@Composable
internal fun QueuePreview(body: String, target: TerminalTarget?) {
    val (text, paths) = remember(body) { body.attachments() }
    var full by remember(body) { mutableStateOf<Inspection?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (text.isNotBlank()) Label(text)
        if (paths.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(paths) { path ->
                if (path.isPhotoPath()) ChatImage("Queued image", path, target, { full = it },
                    Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)))
                else Label(path.substringAfterLast('/'), muted, 13, modifier = Modifier.clickable {
                    full = Inspection("Queued file", path)
                }.padding(vertical = 8.dp))
            }
        }
    }
    full?.let { InspectionDialog(it, false) { full = null } }
}

@Composable
internal fun SentMessage(body: String, target: TerminalTarget?, expand: (Inspection) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((text, paths) in remember(body) { body.messageParts() }) {
            if (text.isNotBlank()) Text(readable(text))
            if (paths.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (path in paths) {
                    if (path.isPhotoPath()) Thumbnail(path, target, expand)
                    else Label(path.substringAfterLast('/'), muted, 13)
                }
            }
        }
    }
}

@Composable
private fun Thumbnail(path: String, target: TerminalTarget?, expand: (Inspection) -> Unit) {
    ChatImage("Attached image", path, target, expand, Modifier.size(96.dp).clip(RoundedCornerShape(10.dp)))
}
