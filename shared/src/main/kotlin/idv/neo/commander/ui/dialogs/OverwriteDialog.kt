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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.utils.formatDate
import idv.neo.commander.utils.grouped

/** 覆蓋確認的決定（TC 覆寫衝突對話框）。 */
enum class OverwriteDecision {
    Replace, ReplaceAll, Skip, SkipAll, Cancel, Rename, Append,
}

/**
 * TC 覆寫衝突對話框：來源與目的大小/日期對照，
 * 替換 / 全部替換 / 跳過 / 全部跳過 / 取消 / 重新命名 / 附加。
 * 附加只支援本機檔案對本機檔案（canAppend=false 時停用並註明）。
 */
@Composable
fun OverwriteDialog(
    srcEntry: FileEntryUi,
    dstEntry: FileEntryUi,
    srcLabel: String,
    dstLabel: String,
    remainingConflicts: Int,
    canAppend: Boolean,
    renameText: String,
    onRenameTextChange: (String) -> Unit,
    onDecision: (OverwriteDecision) -> Unit,
) {
    val colors = LocalCommanderColors.current
    val srcModified = srcEntry.modified
    val dstModified = dstEntry.modified
    val ageHint = when {
        srcModified == null || dstModified == null -> ""
        srcModified > dstModified -> "（來源較新）"
        srcModified < dstModified -> "（目的較新）"
        else -> "（日期相同）"
    }
    DialogScrim(onCancel = { onDecision(OverwriteDecision.Cancel) }) {
        Column(
            modifier = Modifier.width(560.dp)
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .onPreviewKeyEvent { event ->
                    when {
                        event.type == KeyEventType.KeyDown && event.key == Key.Escape -> {
                            onDecision(OverwriteDecision.Cancel); true
                        }
                        else -> false
                    }
                }
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "目的已存在同名檔案，要覆蓋嗎？$ageHint",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            if (remainingConflicts > 0) {
                Spacer(Modifier.height(2.dp))
                BasicText(
                    "之後還有 $remainingConflicts 個同名衝突",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            Spacer(Modifier.height(10.dp))
            BasicText(
                "來源：$srcLabel",
                style = TextStyle(color = colors.ink, fontSize = 12.sp),
                maxLines = 1,
            )
            BasicText(
                "　${grouped(srcEntry.size)} bytes　${formatDate(srcEntry.modified)}",
                style = TextStyle(color = colors.muted, fontSize = 12.sp),
            )
            Spacer(Modifier.height(6.dp))
            BasicText(
                "目的：$dstLabel",
                style = TextStyle(color = colors.ink, fontSize = 12.sp),
                maxLines = 1,
            )
            BasicText(
                "　${grouped(dstEntry.size)} bytes　${formatDate(dstEntry.modified)}",
                style = TextStyle(color = colors.muted, fontSize = 12.sp),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                DialogButton("替換", hot = true) { onDecision(OverwriteDecision.Replace) }
                Spacer(Modifier.width(6.dp))
                DialogButton("全部替換", hot = false) { onDecision(OverwriteDecision.ReplaceAll) }
                Spacer(Modifier.width(6.dp))
                DialogButton("跳過", hot = false) { onDecision(OverwriteDecision.Skip) }
                Spacer(Modifier.width(6.dp))
                DialogButton("全部跳過", hot = false) { onDecision(OverwriteDecision.SkipAll) }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = renameText,
                    onValueChange = onRenameTextChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.ink, fontSize = 12.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.weight(1f)
                        .background(colors.header, RoundedCornerShape(4.dp))
                        .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(6.dp))
                DialogButton("重新命名", hot = false) { onDecision(OverwriteDecision.Rename) }
                Spacer(Modifier.width(6.dp))
                DialogButton(
                    if (canAppend) "附加" else "附加（僅本機檔案）",
                    hot = false,
                    enabled = canAppend,
                ) { onDecision(OverwriteDecision.Append) }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DialogButton("取消 (Esc)", hot = false) {
                    onDecision(OverwriteDecision.Cancel)
                }
            }
        }
    }
}
