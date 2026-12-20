package com.vbam.player

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    repo: RomRepository,
    treeUri: Uri?,
    onPickTree: (Uri) -> Unit,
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("VBA-M · 游戏库", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { picker.launch(null) }) {
                        Icon(Icons.Filled.FolderOpen, "选择 ROM 目录")
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (treeUri == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("还没有选择 ROM 目录")
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { picker.launch(null) }) { Text("选择文件夹") }
                    }
                }
            } else if (roms.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("这个目录里没有 .gba / .gb / .gbc")
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(roms, key = { it.uri.toString() }) { entry ->
                        ListItem(
                            headlineContent = { Text(entry.name) },
                            supportingContent = {
                                Text("%.1f MB".format(entry.size / 1024f / 1024f))
                            },
                            modifier = Modifier.clickable(enabled = !importing) {
                                importing = true
                                Thread {
                                    val file = runCatching { repo.materialize(entry) }.getOrNull()
                                    if (file != null) onOpen(file)
                                    importing = false
                                }.start()
                            },
                        )
                        HorizontalDivider()
                    }
                }
                if (importing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
}
