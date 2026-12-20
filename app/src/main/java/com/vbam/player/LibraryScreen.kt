package com.vbam.player

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    repo: RomRepository,
    treeUri: Uri?,
    onPickTree: (Uri) -> Unit,
    onOpenSettings: () -> Unit,
    onOpen: (File) -> Unit,
) {
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) onPickTree(uri) }

    val roms by produceState<List<RomEntry>>(emptyList(), treeUri) {
        value = treeUri?.let { runCatching { repo.list(it) }.getOrDefault(emptyList()) }
            ?: emptyList()
    }

    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("VBA-M", fontWeight = FontWeight.Bold)
                        Text(
                            if (roms.isEmpty()) "游戏库" else "${roms.size} 个游戏",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, "设置")
                    }
                    IconButton(onClick = { picker.launch(null) }) {
                        Icon(Icons.Filled.FolderOpen, "选择 ROM 目录")
                    }
                },
            )
        }
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                    )
                )
        ) {
            when {
                treeUri == null -> EmptyHint(
                    title = "还没有选择 ROM 目录",
                    subtitle = "选一个放着 .gba / .gb / .gbc 的文件夹，之后会自动记住",
                    action = "选择文件夹",
                    onAction = { picker.launch(null) },
                )

                roms.isEmpty() -> EmptyHint(
                    title = "这个目录里没有可运行的游戏",
                    subtitle = "支持 .gba / .gb / .gbc，会自动扫描子目录",
                    action = "换个文件夹",
                    onAction = { picker.launch(null) },
                )

                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(roms, key = { it.uri.toString() }) { entry ->
                        RomRow(
                            entry = entry,
                            enabled = !importing,
                            onClick = {
                                importing = true
                                error = ""
                                Thread {
                                    val file = runCatching { repo.materialize(entry) }.getOrNull()
                                    if (file != null) onOpen(file) else error = "打开失败：${entry.name}"
                                    importing = false
                                }.start()
                            },
                        )
                    }
                }
            }

            if (importing) {
                LinearProgressIndicator(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(),
                )
            }

            if (error.isNotEmpty()) {
                Surface(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        error,
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun RomRow(entry: RomEntry, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "%.1f MB".format(entry.size / 1024f / 1024f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.Filled.PlayArrow,
                "打开",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun EmptyHint(
    title: String,
    subtitle: String,
    action: String,
    onAction: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = onAction) { Text(action) }
        }
    }
}
