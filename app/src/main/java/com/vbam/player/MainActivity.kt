package com.vbam.player

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import java.io.File

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getSharedPreferences("vbam", MODE_PRIVATE)
        val repo = RomRepository(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF7BD88F))) {
                Surface {
                    val store = remember { SettingsStore(this@MainActivity) }
                    var rom by remember { mutableStateOf<File?>(null) }
                    var showSettings by remember { mutableStateOf(false) }
                    var treeUri by remember {
                        mutableStateOf(prefs.getString("tree", null)?.let(Uri::parse))
                    }

                    val current = rom
                    when {
                        showSettings -> SettingsScreen(
                            store = store,
                            onBack = { showSettings = false },
                        )

                        current == null -> LibraryScreen(
                            repo = repo,
                            treeUri = treeUri,
                            onPickTree = { uri ->
                                contentResolver.takePersistableUriPermission(
                                    uri,
                                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                                )
                                prefs.edit().putString("tree", uri.toString()).apply()
                                treeUri = uri
                            },
                            onOpenSettings = { showSettings = true },
                            onOpen = { rom = it },
                        )

                        else -> GameScreen(
                            rom = current,
                            repo = repo,
                            store = store,
                            onExit = { rom = null },
                        )
                    }
                }
            }
        }
    }
}
