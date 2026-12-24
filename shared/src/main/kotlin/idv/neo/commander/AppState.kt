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

    /**
     * 依選取時記錄的順序回傳（TC 佇列排序＝放入時間順序，一次選多個
     * 整批排入依選取順序，不重新排序）。selected 必須用 LinkedHashSet
     * 維持插入順序，呼叫端指派時勿用一般 Set/HashSet。
     */
    fun selectedEntries(): List<FileEntryUi> {
        val byName = files.associateBy { it.name }
        return selected.mapNotNull { byName[it] }
    }
}

/** 拖放幾何：root 與兩窗格在 window 座標系的位置（plain holder，不觸發重組）。 */
class Geometry {
    var rootPos: Offset = Offset.Zero
    val paneBounds = arrayOfNulls<Rect>(2)
}
