package com.vbam.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation

/** 按键状态只在这里改，按下/抬起立刻同步进 C++，不经过 Compose 重组。 */
class PadState(private val handle: Long) {
    private var mask = 0

    @Synchronized
    fun press(bit: Int, down: Boolean) {
        mask = if (down) mask or bit else mask and bit.inv()
        NativeCore.nativeSetButtons(handle, mask)
    }

    @Synchronized
    fun releaseAll() {
        mask = 0
        NativeCore.nativeSetButtons(handle, 0)
    }
}

private fun Modifier.holdable(bit: Int, pad: PadState): Modifier = pointerInput(bit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        pad.press(bit, true)
        waitForUpOrCancellation(pass = PointerEventPass.Initial)
        pad.press(bit, false)
    }
}

@Composable
private fun PadKey(
    label: String,
    bit: Int,
    pad: PadState,
    size: Int = 56,
    shape: androidx.compose.ui.graphics.Shape = CircleShape,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(size.dp)
            .alpha(0.34f)
            .background(Color.White, shape)
            .holdable(bit, pad),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.Black, fontSize = (size / 3).sp, fontWeight = FontWeight.Bold)
    }
}

/** 半透明虚拟手柄：左十字 + 右 AB + 侧边 LR + 中间 Start/Select。 */
@Composable
fun GamepadOverlay(pad: PadState, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        // 十字键
        Column(Modifier.align(Alignment.BottomStart), horizontalAlignment = Alignment.CenterHorizontally) {
            PadKey("↑", GameKeys.UP, pad, 52)
            Row {
                PadKey("←", GameKeys.LEFT, pad, 52)
                Spacer(Modifier.width(52.dp))
                PadKey("→", GameKeys.RIGHT, pad, 52)
            }
            PadKey("↓", GameKeys.DOWN, pad, 52)
        }

        // A / B
        Row(Modifier.align(Alignment.BottomEnd), verticalAlignment = Alignment.CenterVertically) {
            PadKey("B", GameKeys.B, pad, 62)
            Spacer(Modifier.width(20.dp))
            PadKey("A", GameKeys.A, pad, 62)
        }

        // L / R
        Row(Modifier.align(Alignment.TopStart).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PadKey("L", GameKeys.L, pad, 48, RoundedCornerShape(14.dp))
            PadKey("R", GameKeys.R, pad, 48, RoundedCornerShape(14.dp))
        }

        // Start / Select
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PadKey("SELECT", GameKeys.SELECT, pad, 44, RoundedCornerShape(22.dp))
            PadKey("START", GameKeys.START, pad, 44, RoundedCornerShape(22.dp))
        }
    }
}
