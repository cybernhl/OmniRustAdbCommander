package idv.neo.commander

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.theme.TcClassicColors
import idv.neo.commander.ui.CommanderApp

// ---------------------------------------------------------------------------
// 入口：接 commander-core（JNI）。native 載入失敗不 crash，顯示錯誤狀態。
// 快捷鍵在 Window 層攔截，實際動作由 CommanderApp 經 WindowActions 註冊；
// Ctrl/Shift 狀態也在這層追蹤，供多選點選與拖放判斷（clickable 不給修飾鍵）。
// ---------------------------------------------------------------------------

fun main() = application {
    val windowState = rememberWindowState(size = DpSize(1280.dp, 860.dp))
    val actions = remember { WindowActions() }
    var ctrlDown by remember { mutableStateOf(false) }
    var shiftDown by remember { mutableStateOf(false) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "OmniCommander",
        state = windowState,
        onPreviewKeyEvent = { event ->
            when (event.key) {
                Key.CtrlLeft, Key.CtrlRight -> {
                    ctrlDown = event.type == KeyEventType.KeyDown; false
                }
                Key.ShiftLeft, Key.ShiftRight -> {
                    shiftDown = event.type == KeyEventType.KeyDown; false
                }
                else -> {
                    if (event.type != KeyEventType.KeyDown || actions.dialogOpen()) {
                        // 對話框開著時全域快捷鍵不攔截，讓輸入框收到按鍵；
                        // Enter/Esc 由對話框自己的 onPreviewKeyEvent 處理。
                        false
                    } else when {
                        event.key == Key.F5 -> { actions.copy(); true }
                        event.key == Key.F6 -> { actions.move(); true }
                        event.key == Key.F7 -> { actions.mkdir(); true }
                        event.key == Key.F8 -> { actions.delete(); true }
                        event.isCtrlPressed && event.key == Key.R -> { actions.reload(); true }
                        event.isCtrlPressed && event.key == Key.A -> { actions.selectAll(); true }
                        else -> false
                    }
                }
            }
        },
    ) {
        var theme by remember { mutableStateOf(TcClassicColors) }
        CompositionLocalProvider(LocalCommanderColors provides theme) {
            CommanderApp(
                onThemeChange = { theme = it },
                onExit = { exitApplication() },
                actions = actions,
                modifiers = { Modifiers(ctrlDown, shiftDown) },
            )
        }
    }
}
