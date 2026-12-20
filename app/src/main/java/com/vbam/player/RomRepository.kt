package com.vbam.player

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

data class RomEntry(val uri: Uri, val name: String, val size: Long)

/**
 * ROM 目录来自 SAF（用户选一次，持久授权）。核心只认真实文件路径，
 * 所以首次打开会把 ROM 拷到私有目录，之后直接复用缓存。
 */
class RomRepository(private val context: Context) {

    private val romDir: File get() = File(context.filesDir, "roms").apply { mkdirs() }
    private val saveDir: File get() = File(context.filesDir, "saves").apply { mkdirs() }

    fun list(treeUri: Uri): List<RomEntry> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val out = ArrayList<RomEntry>()
        walk(root, out, 0)
        return out.sortedBy { it.name.lowercase() }
    }

    private fun walk(dir: DocumentFile, out: MutableList<RomEntry>, depth: Int) {
        if (depth > 4) return
        for (f in dir.listFiles()) {
            if (f.isDirectory) walk(f, out, depth + 1)
            else if (f.isFile && f.name?.endsWith(".gba", true) == true ||
                f.name?.endsWith(".gb", true) == true ||
                f.name?.endsWith(".gbc", true) == true
            ) {
                out += RomEntry(f.uri, f.name ?: "unknown", f.length())
            }
        }
    }

    /** 拷贝到私有目录，返回真实路径；同名同大小则跳过。 */
    fun materialize(entry: RomEntry): File {
        val target = File(romDir, entry.name.replace(Regex("[^\\w.\\-]"), "_"))
        if (target.exists() && target.length() == entry.size) return target
        context.contentResolver.openInputStream(entry.uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output, 1 shl 16) }
        }
        return target
    }

    fun batteryFile(rom: File): File = File(saveDir, rom.nameWithoutExtension + ".sav")

    fun stateDir(rom: File): File =
        File(context.filesDir, "states/${rom.nameWithoutExtension}").apply { mkdirs() }
}
