package com.vbam.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * 金手指页：列表（开关 / 删除）+ 新增表单。
 * 码只在下次装载 ROM 时注入核心，所以这里给出「改完后重进游戏生效」的提示。
 */
@Composable
fun CheatsDialog(
    store: CheatStore,
    onDismiss: () -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var kind by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .padding(12.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("金手指", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                Text(
                    "支持 GameShark / Action Replay、CodeBreaker、AR v3。改动在下一次进入游戏时注入。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))

                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (store.cheats.isEmpty()) {
                        Text(
                            "还没有添加任何码。",
                            Modifier.padding(vertical = 24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    store.cheats.forEachIndexed { index, cheat ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Switch(
                                checked = cheat.enabled,
                                onCheckedChange = { store.setEnabled(index, it) },
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(cheat.desc, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${cheat.kindLabel} · ${cheat.code}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { store.remove(index) }) {
                                Text("删除", color = Color(0xFFFF7A7A))
                            }
                        }
                        HorizontalDivider()
                    }

                    if (adding) {
                        Spacer(Modifier.height(10.dp))
                        Text("类型", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "GameShark", 1 to "CodeBreaker", 2 to "AR v3").forEach { (k, label) ->
                                FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(label) })
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it },
                            label = { Text("码，例如 82005274 0001") },
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = desc,
                            onValueChange = { desc = it },
                            label = { Text("备注（可空）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    store.add(kind, code, desc)
                                    code = ""
                                    desc = ""
                                    adding = false
                                },
                            ) { Text("保存") }
                            OutlinedButton(onClick = { adding = false }) { Text("取消") }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                }

                Button(
                    onClick = { adding = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("添加金手指") }
            }
        }
    }
}
