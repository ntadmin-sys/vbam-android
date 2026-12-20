package com.vbam.player

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import java.io.File

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("vbam", MODE_PRIVATE)
        val repo = RomRepository(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF7BD88F))) {
                Surface {
                    var rom by remember { mutableStateOf<File?>(null) }
                    var treeUri by remember {
                        mutableStateOf(prefs.getString("tree", null)?.let(Uri::parse))
                    }

                    val current = rom
                    if (current == null) {
                        LibraryScreen(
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
                            onOpen = { rom = it },
                        )
                    } else {
                        GameScreen(rom = current, repo = repo, onExit = { rom = null })
                    }
                }
            }
        }
    }
}
