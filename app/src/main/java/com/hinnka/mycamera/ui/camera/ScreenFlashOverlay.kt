package com.hinnka.mycamera.ui.camera

import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex

/**
 * 前置摄像头屏幕闪烁全屏白色补光叠加层。
 *
 * 按 Android Camera2 Screen Flash 官方实现准则：
 * 1. 使用纯白（#FFFFFF）高优先级视图覆盖全部界面元素；
 * 2. 将窗口亮度临时调至最大（1.0f）并在拍摄结束或组件销毁时恢复原亮度；
 * 3. 等待白色叠加层完成提交渲染后回调通知 Camera2 继续执行外接闪光灯 AE 模式与预拍测光流程。
 */
@Composable
internal fun ScreenFlashOverlay(
    window: Window?,
    isActive: Boolean,
    requestId: Long,
    onUiApplied: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var previousBrightness by remember(window) { mutableStateOf<Float?>(null) }
    val latestOnUiApplied by rememberUpdatedState(onUiApplied)

    DisposableEffect(window, isActive) {
        if (window != null && isActive) {
            val attrs = window.attributes
            if (previousBrightness == null) {
                previousBrightness = attrs.screenBrightness
            }
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            window.attributes = attrs
        }

        onDispose {
            val savedBrightness = previousBrightness
            if (window != null && savedBrightness != null) {
                val attrs = window.attributes
                attrs.screenBrightness = savedBrightness
                window.attributes = attrs
                previousBrightness = null
            }
        }
    }

    LaunchedEffect(isActive, requestId) {
        if (!isActive || requestId == 0L) return@LaunchedEffect
        // 等待白色叠加层完成两帧提交，确保屏幕实际点亮后再进入 Camera2 预拍测光阶段。
        withFrameNanos { }
        withFrameNanos { }
        latestOnUiApplied(requestId)
    }

    if (isActive) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .zIndex(Float.MAX_VALUE)
                .background(Color.White)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        )
    }
}
