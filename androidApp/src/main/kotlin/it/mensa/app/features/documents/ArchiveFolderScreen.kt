package it.mensa.app.features.documents

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.TextSnippet
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import it.mensa.app.support.tr
import it.mensa.app.ui.components.MensaScaffold
import it.mensa.shared.archive.ArchiveNode
import it.mensa.shared.archive.ArchiveNodeKind
import it.mensa.shared.archive.DocumentFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Una cartella di un archivio estratto.
 *
 * L'elenco lo da' `shared` ([DocumentFiles.list]); qui c'e' solo come
 * toccarlo: cartella -> si entra, PDF o archivio -> si apre nel visore
 * dell'app, il resto -> "apri con" di sistema.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveFolderScreen(
    path: String,
    onBack: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val nodes by produceState<List<ArchiveNode>?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) { DocumentFiles.list(path) }
    }
    MensaScaffold(
        topBar = {
            TopAppBar(
                title = { Text(File(path).name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = tr("common.back", fallback = "Indietro"))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            val list = nodes
            if (list == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                ArchiveNodeList(
                    nodes = list,
                    skipped = 0,
                    onOpenFolder = onOpenFolder,
                    onOpenFile = onOpenFile,
                )
            }
        }
    }
}

/** Le voci di una cartella, con condivisione per i file. */
@Composable
fun ArchiveNodeList(
    nodes: List<ArchiveNode>,
    skipped: Int,
    onOpenFolder: (String) -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val context = LocalContext.current
    if (nodes.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                tr("addons.documents.folder_empty", fallback = "Cartella vuota"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (skipped > 0) {
            item(key = "skipped") {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Info, contentDescription = null) },
                    headlineContent = {
                        Text(
                            tr(
                                "addons.documents.archive_skipped",
                                fallback = "{count} file non si sono potuti aprire (protetti o danneggiati).",
                                "count" to skipped,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
        items(nodes, key = { it.path }) { node ->
            ListItem(
                leadingContent = {
                    Icon(
                        iconFor(node.kind),
                        contentDescription = null,
                        tint = if (node.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text(node.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    Text(
                        if (node.isDirectory) {
                            tr("addons.documents.folder_items", fallback = "{count} elementi", "count" to node.size)
                        } else {
                            Formatter.formatShortFileSize(context, node.size)
                        },
                    )
                },
                trailingContent = if (node.isDirectory) {
                    null
                } else {
                    {
                        IconButton(onClick = { DocumentIntents.share(context, File(node.path)) }) {
                            Icon(Icons.Outlined.Share, contentDescription = tr("common.share", fallback = "Condividi"))
                        }
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    // Tutto passa dal visore dell'app, che sa leggere quasi
                    // tutto e per il resto offre "apri con" e condividi.
                    if (node.isDirectory) onOpenFolder(node.path) else onOpenFile(node.path)
                },
            )
            HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

private fun iconFor(kind: ArchiveNodeKind): ImageVector = when (kind) {
    ArchiveNodeKind.FOLDER -> Icons.Outlined.Folder
    ArchiveNodeKind.PDF -> Icons.Outlined.PictureAsPdf
    ArchiveNodeKind.IMAGE -> Icons.Outlined.Image
    ArchiveNodeKind.TEXT -> Icons.Outlined.TextSnippet
    ArchiveNodeKind.WORD -> Icons.Outlined.Description
    ArchiveNodeKind.SPREADSHEET -> Icons.Outlined.TableChart
    ArchiveNodeKind.PRESENTATION -> Icons.Outlined.Slideshow
    ArchiveNodeKind.ARCHIVE -> Icons.Outlined.FolderZip
    ArchiveNodeKind.EMAIL -> Icons.Outlined.Email
    ArchiveNodeKind.AUDIO -> Icons.Outlined.AudioFile
    ArchiveNodeKind.VIDEO -> Icons.Outlined.VideoFile
    ArchiveNodeKind.OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

/**
 * Condividere e "aprire con" un file della cache, passando dal FileProvider.
 *
 * Si condivide sempre il file, mai l'indirizzo: un `/api/files/...` passato a
 * qualcun altro risponde 404, perche' il backend serve gli allegati solo a chi
 * ha la nostra sessione.
 */
object DocumentIntents {
    /** [text] e' la didascalia che alcune app (WhatsApp, Telegram) mettono accanto al file. */
    fun share(context: Context, file: File, text: String? = null) {
        val uri = uriFor(context, file) ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = DocumentFiles.mimeTypeOf(file.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            text?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_TEXT, it) }
            // Senza ClipData il foglio di condivisione non ha il permesso di leggere il file per l'anteprima.
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(send, file.name)) }
    }

    /** `false` se nessuna app sa aprire il file. */
    fun open(context: Context, file: File): Boolean {
        val uri = uriFor(context, file) ?: return false
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, DocumentFiles.mimeTypeOf(file.name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(view)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    private fun uriFor(context: Context, file: File) =
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }.getOrNull()
}
