package idv.neo.commander.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------
// Theme：三套配色，之後加新配色只要多一組 CommanderColors。
// 不用 Material3 預設臉，顏色 token 全部自己定義，經 CompositionLocal 傳遞。
// ---------------------------------------------------------------------------

data class CommanderColors(
    val name: String,
    val bg: Color,
    val pane: Color,
    val header: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val accent: Color,
    val onAccent: Color,
    val selection: Color,
    val onSelection: Color,
    val progress: Color,
    val button: Color,
)

val TcClassicColors = CommanderColors(
    name = "TC 經典淺色",
    bg = Color(0xFFF0F0F0),
    pane = Color(0xFFFFFFFF),
    header = Color(0xFFE4E4E4),
    ink = Color(0xFF111111),
    muted = Color(0xFF666666),
    line = Color(0xFFC8C8C8),
    accent = Color(0xFF000080),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFFCCE4FF),
    onSelection = Color(0xFF000000),
    progress = Color(0xFF2E7D32),
    button = Color(0xFFE8E8E8),
)

val DarkProColors = CommanderColors(
    name = "深色專業",
    bg = Color(0xFF1E1F22),
    pane = Color(0xFF26282C),
    header = Color(0xFF2D2F33),
    ink = Color(0xFFE8E8E8),
    muted = Color(0xFF9A9DA3),
    line = Color(0xFF3A3D42),
    accent = Color(0xFF2F5AA8),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFF2F4A73),
    onSelection = Color(0xFFFFFFFF),
    progress = Color(0xFF4DA3FF),
    button = Color(0xFF33363B),
)

val SlateColors = CommanderColors(
    name = "青灰清爽",
    bg = Color(0xFFDFE7EE),
    pane = Color(0xFFF7FAFC),
    header = Color(0xFFC9D6E2),
    ink = Color(0xFF16303F),
    muted = Color(0xFF5B7484),
    line = Color(0xFFAEBFCC),
    accent = Color(0xFF0F766E),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFFBFE3DD),
    onSelection = Color(0xFF07332E),
    progress = Color(0xFF0F766E),
    button = Color(0xFFEEF4F8),
)

val AllThemes = listOf(TcClassicColors, DarkProColors, SlateColors)

val LocalCommanderColors = staticCompositionLocalOf { TcClassicColors }
