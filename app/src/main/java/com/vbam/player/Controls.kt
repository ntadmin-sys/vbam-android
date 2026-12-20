package com.vbam.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 按键状态只在这里改，按下/抬起立刻同步进 C++，不经过 Compose 重组。 */
class PadState(private val handle: Long) {
    private var mask = 0

    /** 引擎销毁后置 false：界面可能比原生对象活得久，不能拿旧 handle 继续写。 */
    @Volatile
    private var alive = true

    @Synchronized
    fun press(bit: Int, down: Boolean) {
        if (!alive) return
        mask = if (down) mask or bit else mask and bit.inv()
        NativeCore.nativeSetButtons(handle, mask)
    }

    @Synchronized
    fun releaseAll() {
        if (!alive) return
        mask = 0
        // nativeSetButtons 走的是登记表校验，句柄失效时是安全的空操作
        runCatching { NativeCore.nativeSetButtons(handle, 0) }
    }

    @Synchronized
    fun close() {
        alive = false
        mask = 0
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
    alpha: Float,
    diameter: Int,
    shape: Shape = CircleShape,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(diameter.dp)
            .alpha(alpha)
            .background(Color.White, shape)
            .holdable(bit, pad),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = Color(0xFF101014),
            fontSize = (diameter / 3.2f).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 半透明虚拟手柄，分成互不重叠的五个区：
 * 左下十字、右下 AB、底部中间 SELECT/START、左右上角 L/R（下移避开顶部工具条）。
 */
@Composable
fun GamepadOverlay(
    pad: PadState,
    alpha: Float,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    fun dp(base: Int) = (base * scale).toInt().coerceAtLeast(28)

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // 十字键
        Column(
            Modifier.align(Alignment.BottomStart),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PadKey("↑", GameKeys.UP, pad, alpha, dp(52))
            Row {
                PadKey("←", GameKeys.LEFT, pad, alpha, dp(52))
                Spacer(Modifier.width(dp(52).dp))
                PadKey("→", GameKeys.RIGHT, pad, alpha, dp(52))
            }
            PadKey("↓", GameKeys.DOWN, pad, alpha, dp(52))
        }

        // A / B
        Row(
            Modifier.align(Alignment.BottomEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PadKey("B", GameKeys.B, pad, alpha, dp(62))
            Spacer(Modifier.width(dp(18).dp))
            PadKey("A", GameKeys.A, pad, alpha, dp(62))
        }

        // SELECT / START：底部正中，稍微上移避免和手势条重叠
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dp(8).dp),
            horizontalArrangement = Arrangement.spacedBy(dp(10).dp),
        ) {
            PadKey("SELECT", GameKeys.SELECT, pad, alpha, dp(46), RoundedCornerShape(23.dp))
            PadKey("START", GameKeys.START, pad, alpha, dp(46), RoundedCornerShape(23.dp))
        }

        // L / R：贴左右边缘，整行下移给顶部工具条让位
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = dp(44).dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PadKey("L", GameKeys.L, pad, alpha, dp(46), RoundedCornerShape(16.dp))
            PadKey("R", GameKeys.R, pad, alpha, dp(46), RoundedCornerShape(16.dp))
        }
    }
}

/** 横向胶囊键：宽高分开给，SELECT/START 这种长名字用它。 */
@Composable
private fun PadKeyWide(
    label: String,
    bit: Int,
    pad: PadState,
    alpha: Float,
    width: Int,
    height: Int,
    shape: Shape,
) {
    Box(
        Modifier
            .size(width.dp, height.dp)
            .alpha(alpha)
            .background(Color.White, shape)
            .holdable(bit, pad),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = Color(0xFF101014),
            fontSize = (height / 2.4f).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 竖屏专用面板：手柄放在画面下方独立一块里，不再浮在像素上。
 * 竖屏屏幕窄，十字键和 AB 各自竖排，中间塞 SELECT/START。
 */
@Composable
fun GamepadPanel(
    pad: PadState,
    alpha: Float,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    fun dp(base: Int) = (base * scale).toInt().coerceIn(26, 74)

    Surface(color = Color(0xFF0B0B0E), modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                PadKey("L", GameKeys.L, pad, alpha, dp(44), RoundedCornerShape(14.dp))
                PadKey("R", GameKeys.R, pad, alpha, dp(44), RoundedCornerShape(14.dp))
            }

            Spacer(Modifier.height(4.dp))

            // SELECT / START 上移一层，横着并排放在十字键和 AB 上面
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PadKeyWide(
                    "SELECT", GameKeys.SELECT, pad, alpha, dp(96), dp(34), RoundedCornerShape(dp(17).dp)
                )
                Spacer(Modifier.width(dp(16).dp))
                PadKeyWide(
                    "START", GameKeys.START, pad, alpha, dp(96), dp(34), RoundedCornerShape(dp(17).dp)
                )
            }

            Spacer(Modifier.height(6.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PadKey("↑", GameKeys.UP, pad, alpha, dp(46))
                    Row {
                        PadKey("←", GameKeys.LEFT, pad, alpha, dp(46))
                        Spacer(Modifier.width(dp(46).dp))
                        PadKey("→", GameKeys.RIGHT, pad, alpha, dp(46))
                    }
                    PadKey("↓", GameKeys.DOWN, pad, alpha, dp(46))
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    PadKey("B", GameKeys.B, pad, alpha, dp(54))
                    Spacer(Modifier.width(dp(10).dp))
                    PadKey("A", GameKeys.A, pad, alpha, dp(54))
                }
            }
        }
    }
}
