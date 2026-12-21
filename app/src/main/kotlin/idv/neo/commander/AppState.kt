package idv.neo.commander

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.model.Location

class WindowActions {
    var copy: () -> Unit = {}
    var move: () -> Unit = {}
    var mkdir: () -> Unit = {}
    var delete: () -> Unit = {}
    var reload: () -> Unit = {}
    var selectAll: () -> Unit = {}
    var dialogOpen: () -> Boolean = { false }
}

data class Modifiers(val ctrl: Boolean, val shift: Boolean)

class PaneState(initial: Location) {
    var location by mutableStateOf(initial)
    var files by mutableStateOf<List<FileEntryUi>>(emptyList())
    var selected by mutableStateOf<Set<String>>(emptySet())
    var anchorIndex: Int? = null

    fun selectedEntries(): List<FileEntryUi> = files.filter { it.name in selected }
}

/** 拖放幾何：root 與兩窗格在 window 座標系的位置（plain holder，不觸發重組）。 */
class Geometry {
    var rootPos: Offset = Offset.Zero
    val paneBounds = arrayOfNulls<Rect>(2)
}
