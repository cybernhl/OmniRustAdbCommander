package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.model.Location
import idv.neo.commander.theme.AllThemes
import idv.neo.commander.theme.CommanderColors
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.utils.tcPath

@Composable
fun MenuBar(
    onThemeChange: (CommanderColors) -> Unit,
    onMenuClick: (String) -> Unit,
) {
    val colors = LocalCommanderColors.current
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.bg)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf("File", "Mark", "Commands", "Net", "Show", "Configuration", "Start")
            .forEach { menu ->
                BasicText(
                    menu,
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.clickable { onMenuClick(menu) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        Spacer(Modifier.weight(1f))
        AllThemes.forEach { theme ->
            Box(
                modifier = Modifier
                    .padding(start = 3.dp)
                    .background(
                        if (theme == colors) colors.accent else colors.button,
                    )
                    .border(1.dp, colors.line)
                    .clickable { onThemeChange(theme) }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                BasicText(
                    theme.name,
                    style = TextStyle(
                        color = if (theme == colors) colors.onAccent else colors.ink,
                        fontSize = 11.sp,
                    ),
                )
            }
        }
    }
}

/** TC 工具列：只放真的有功能的符號按鈕。 */
@Composable
fun ToolBar(
    onReload: () -> Unit,
    onParent: () -> Unit,
    onMkdir: () -> Unit,
    onDelete: () -> Unit,
    onSwap: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    val buttons = listOf(
        "⟳" to onReload,
        "↑" to onParent,
        "＋" to onMkdir,
        "✕" to onDelete,
        "⇄" to onSwap,
    )
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.bg)
            .border(1.dp, colors.line)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        buttons.forEach { (label, action) ->
            Box(
                modifier = Modifier.padding(end = 2.dp)
                    .background(colors.button)
                    .border(1.dp, colors.line)
                    .clickable { action() }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(color = colors.ink, fontSize = 13.sp),
                )
            }
        }
    }
}

/** TC 命令列：active 路徑 + > 輸入框，Enter 跳到輸入路徑。 */
@Composable
fun CommandLine(
    location: Location,
    text: String,
    onTextChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, colors.line)
            .background(colors.pane)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            tcPath(location) + ">",
            style = TextStyle(color = colors.ink, fontSize = 12.sp),
        )
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            singleLine = true,
            textStyle = TextStyle(color = colors.ink, fontSize = 12.sp),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f)
                .onFocusChanged { onFocusChange(it.isFocused) }
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown &&
                        (event.key == Key.Enter || event.key == Key.NumPadEnter)
                    ) {
                        onSubmit(); true
                    } else {
                        false
                    }
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}
