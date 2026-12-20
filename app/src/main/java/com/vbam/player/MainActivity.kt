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
import androidx.compose.runtime.saveable.rememberSaveable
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
                    // 用 rememberSaveable 存路径：旋转屏幕重建 Activity 时仍停在同一款游戏，
                    // 模拟器本体由 GameViewModel 保活，不会被销毁
                    var romPath by rememberSaveable { mutableStateOf<String?>(null) }
                    var showSettings by rememberSaveable { mutableStateOf(false) }
                    var treeUri by remember {
                        mutableStateOf(prefs.getString("tree", null)?.let(Uri::parse))
                    }

                    val current = romPath?.let { File(it) }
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
                            onOpen = { romPath = it.absolutePath },
                        )

                        else -> GameScreen(
                            rom = current,
                            store = store,
                            onExit = { romPath = null },
                        )
                    }
                }
            }
        }
    }
}
