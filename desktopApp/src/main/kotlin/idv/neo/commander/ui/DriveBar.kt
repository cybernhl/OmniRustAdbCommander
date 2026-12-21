package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import idv.neo.commander.model.DeviceInfoUi
import idv.neo.commander.model.Endpoint
import idv.neo.commander.model.Location
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.utils.grouped
import idv.neo.commander.utils.rootLabel
import java.io.File
import javax.swing.filechooser.FileSystemView

/**
 * 每個窗格自己的磁碟下拉框（TC 形式）：顯示目前磁碟字母，點開清單
 * 各磁碟字母+標籤、ADB 裝置、最後 Network Neighborhood；旁邊顯示
 * 該磁碟可用空間，最右邊 ⟳ 重讀該窗格。
 */
@Composable
fun PaneDriveBar(
    location: Location,
    localRoots: List<String>,
    devices: List<DeviceInfoUi>,
    onNavigate: (Location) -> Unit,
    onNetworkNeighborhood: () -> Unit,
    onReload: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    var expanded by remember { mutableStateOf(false) }
    val currentRoot = if (location.endpoint is Endpoint.Local) {
        localRoots
            .filter { location.path.startsWith(it, ignoreCase = true) }
            .maxByOrNull { it.length }
    } else {
        null
    }
    val driveLetter = when (val e = location.endpoint) {
        Endpoint.Local -> currentRoot?.let { rootLabel(it).lowercase() } ?: "?"
        is Endpoint.Adb -> "\\"
    }
    val volumeLabels = remember(localRoots) {
        localRoots.associateWith { root ->
            runCatching {
                FileSystemView.getFileSystemView()
                    .getSystemDisplayName(File(root))
                    .substringBefore(" (")
                    .trim()
            }.getOrDefault("")
        }
    }
    val spaceText = when (val e = location.endpoint) {
        Endpoint.Local -> currentRoot?.let { root ->
            val file = File(root)
            val freeK = file.usableSpace / 1024
            val totalK = file.totalSpace / 1024
            val label = volumeLabels[root].orEmpty()
            (if (label.isNotEmpty()) "[$label] " else "") +
                "${grouped(freeK)} k of ${grouped(totalK)} k free"
        } ?: ""
        is Endpoint.Adb -> "ADB · ${e.serial}"
    }
    Box(modifier = Modifier.fillMaxWidth().zIndex(2f)) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .background(colors.header)
                .padding(horizontal = 3.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.background(colors.pane)
                    .border(1.dp, colors.line)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    driveLetter,
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.width(28.dp),
                )
                BasicText(
                    "▾",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            Spacer(Modifier.width(6.dp))
            BasicText(
                spaceText,
                style = TextStyle(color = colors.ink, fontSize = 12.sp),
                modifier = Modifier.weight(1f),
            )
            Chip("⟳", highlighted = false, onClick = onReload)
        }
        if (expanded) {
            Column(
                modifier = Modifier.offset(y = 26.dp)
                    .width(260.dp)
                    .background(colors.pane)
                    .border(1.dp, colors.line)
                    .padding(vertical = 2.dp),
            ) {
                localRoots.forEach { root ->
                    val label = volumeLabels[root].orEmpty()
                    val selected = root == currentRoot
                    BasicText(
                        rootLabel(root).lowercase().removeSuffix(":") +
                            if (label.isNotEmpty()) "  $label" else "",
                        style = TextStyle(
                            color = if (selected) colors.onAccent else colors.ink,
                            fontSize = 12.sp,
                        ),
                        modifier = Modifier.fillMaxWidth()
                            .background(
                                if (selected) colors.accent else Color.Transparent
                            )
                            .clickable {
                                expanded = false
                                onNavigate(Location.local(root))
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                devices.forEach { device ->
                    BasicText(
                        "\\  ADB · ${device.serial}" +
                            if (device.state != "device") " (${device.state})" else "",
                        style = TextStyle(color = colors.ink, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth()
                            .clickable {
                                expanded = false
                                onNavigate(Location.adb(device.serial, "/sdcard"))
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                BasicText(
                    "\\  Network Neighborhood",
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            expanded = false
                            onNetworkNeighborhood()
                        }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
fun Chip(label: String, highlighted: Boolean, onClick: () -> Unit) {
    val colors = LocalCommanderColors.current
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .background(if (highlighted) colors.selection else colors.button, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = if (highlighted) colors.onSelection else colors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}
