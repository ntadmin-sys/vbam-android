package com.vbam.player

import android.content.Context
import androidx.compose.runtime.mutableStateListOf

/** 一条金手指。kind：0 GameShark/AR v1-2，1 CodeBreaker，2 AR v3。 */
data class Cheat(
    val kind: Int,
    val code: String,
    val desc: String,
    val enabled: Boolean = true,
) {
    val kindLabel: String
        get() = when (kind) {
            0 -> "GameShark"
            1 -> "CodeBreaker"
            else -> "AR v3"
        }
}

/**
 * 金手指仓库：只管「有哪些码、开没开」，真正的注入在 GameViewModel 装载 ROM 后推给 C++。
 * 存成一行一条，字段用 \u0001 分隔（用户输入的码里不会出现这个字符）。
 */
class CheatStore(context: Context) {

    private val prefs = context.getSharedPreferences("vbam_cheats", Context.MODE_PRIVATE)
    private val list = mutableStateListOf<Cheat>()

    init {
        load()
    }

    val cheats: List<Cheat> get() = list

    fun add(kind: Int, code: String, desc: String) {
        val cleanCode = code.replace("\u0001", "").replace("\n", "").trim()
        if (cleanCode.isEmpty()) return
        list.add(Cheat(kind, cleanCode, desc.replace("\u0001", "").replace("\n", "").trim().ifEmpty { cleanCode }))
        persist()
    }

    fun remove(index: Int) {
        if (index !in list.indices) return
        list.removeAt(index)
        persist()
    }

    fun setEnabled(index: Int, on: Boolean) {
        if (index !in list.indices) return
        list[index] = list[index].copy(enabled = on)
        persist()
    }

    private fun load() {
        val raw = prefs.getString("list", "").orEmpty()
        if (raw.isEmpty()) return
        raw.split("\n").forEach { line ->
            val f = line.split("\u0001")
            if (f.size >= 4) {
                list.add(
                    Cheat(
                        kind = f[0].toIntOrNull() ?: 0,
                        code = f[2],
                        desc = f[3],
                        enabled = f[1] == "1",
                    )
                )
            }
        }
    }

    private fun persist() {
        val text = list.joinToString("\n") { "${it.kind}\u0001${if (it.enabled) 1 else 0}\u0001${it.code}\u0001${it.desc}" }
        prefs.edit().putString("list", text).apply()
    }
}
