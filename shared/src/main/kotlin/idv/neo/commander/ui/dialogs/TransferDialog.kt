package idv.neo.commander.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.model.Location
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.ui.Chip

/** 覆蓋處理預設（F5/F6「選項」）：逐一詢問 / 全部替換 / 全部跳過。 */
enum class OverwritePolicy { Ask, ReplaceAll, SkipAll }

/**
 * TC F5 複製 / F6 移動對話框：目的路徑可編輯、檔案類型過濾遮罩、
 * 確定 / F2 隊列 / 資料夾目錄（常用目錄清單）/ 選項 / 取消。
 * 本版傳輸一律走背景佇列；F2 隊列 = 加入佇列並顯示佇列視窗。
 */
@Composable
fun TransferDialog(
    move: Boolean,
    names: List<String>,
    dstEndpointLabel: String,
    dstText: String,
    onDstTextChange: (String) -> Unit,
    mask: String,
    onMaskChange: (String) -> Unit,
    policy: OverwritePolicy,
    onPolicyChange: (OverwritePolicy) -> Unit,
    hotlist: List<Pair<String, Location>>,
    onPickHotlist: (Location) -> Unit,
    onConfirm: (viaQueue: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    var showHotlist by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    DialogScrim(onCancel = onCancel) {
        Column(
            modifier = Modifier.width(560.dp)
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .onPreviewKeyEvent { event ->
                    when {
                        event.type == KeyEventType.KeyDown &&
                            (event.key == Key.Enter || event.key == Key.NumPadEnter) -> {
                            onConfirm(false); true
                        }
                        event.type == KeyEventType.KeyDown && event.key == Key.F2 -> {
                            onConfirm(true); true
                        }
                        event.type == KeyEventType.KeyDown && event.key == Key.Escape -> {
                            onCancel(); true
                        }
                        else -> false
                    }
                }
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                if (move) "移動 ${names.size} 個項目到：" else "複製 ${names.size} 個項目到：",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                names.take(4).joinToString("、") +
                    if (names.size > 4) " …共 ${names.size} 個" else "",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
                maxLines = 2,
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                "目的（$dstEndpointLabel）：",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(2.dp))
            BasicTextField(
                value = dstText,
                onValueChange = onDstTextChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.ink, fontSize = 13.sp),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth()
                    .background(colors.header, RoundedCornerShape(4.dp))
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp)
                    .focusRequester(focusRequester),
            )
            if (showHotlist) {
                Spacer(Modifier.height(4.dp))
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(colors.header, RoundedCornerShape(4.dp))
                        .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                        .padding(6.dp),
                ) {
                    hotlist.forEach { (label, location) ->
                        BasicText(
                            label,
                            style = TextStyle(color = colors.ink, fontSize = 12.sp),
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    onPickHotlist(location)
                                    showHotlist = false
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    "檔案類型：",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
                BasicTextField(
                    value = mask,
                    onValueChange = onMaskChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.ink, fontSize = 12.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.width(220.dp)
                        .background(colors.header, RoundedCornerShape(4.dp))
                        .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
                Spacer(Modifier.width(6.dp))
                BasicText(
                    "例：*.txt;*.jpg（資料夾不受遮罩影響）",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            if (showOptions) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText(
                        "覆蓋處理：",
                        style = TextStyle(color = colors.muted, fontSize = 11.sp),
                    )
                    Chip("詢問", highlighted = policy == OverwritePolicy.Ask) {
                        onPolicyChange(OverwritePolicy.Ask)
                    }
                    Chip("全部替換", highlighted = policy == OverwritePolicy.ReplaceAll) {
                        onPolicyChange(OverwritePolicy.ReplaceAll)
                    }
                    Chip("全部跳過", highlighted = policy == OverwritePolicy.SkipAll) {
                        onPolicyChange(OverwritePolicy.SkipAll)
                    }
                }
                Spacer(Modifier.height(4.dp))
                BasicText(
                    "☐ 複製 NTFS 權限（未支援）　☐ 複製時間戳記（未支援）",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            Spacer(Modifier.height(6.dp))
            BasicText(
                "傳輸一律走背景佇列依序執行；F2 隊列會加入佇列並顯示佇列視窗。",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                DialogButton("資料夾目錄", hot = false) { showHotlist = !showHotlist }
                Spacer(Modifier.width(6.dp))
                DialogButton("選項", hot = false) { showOptions = !showOptions }
                Spacer(Modifier.weight(1f))
                DialogButton("取消 (Esc)", hot = false, onClick = onCancel)
                Spacer(Modifier.width(6.dp))
                DialogButton("F2 隊列", hot = false) { onConfirm(true) }
                Spacer(Modifier.width(6.dp))
                DialogButton("確定 (Enter)", hot = true) { onConfirm(false) }
            }
        }
    }
}
