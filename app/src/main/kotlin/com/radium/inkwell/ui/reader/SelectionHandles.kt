package com.radium.inkwell.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.SelectionHandlePosition
import com.radium.inkwell.ui.components.Dimens
import kotlin.math.floor
import kotlin.math.sqrt

private val handleStem = Dimens.selectionHandleStem
private val handleRadius = Dimens.selectionHandleKnob / 2
private val handleTouchRadius = Dimens.touchTarget / 2

/** 用实际工具条尺寸检测手柄触区，只有占住触区时才把工具条往上挪。 */
internal fun selectionToolbarAlignment(
    handles: Collection<SelectionHandlePosition>,
    bottomPadding: Dp,
    density: Density,
): Alignment = with(density) {
    val padding = bottomPadding.roundToPx()
    val stem = handleStem.toPx()
    val radius = handleTouchRadius.toPx()
    Alignment { size, space, direction ->
        val bottom = Alignment.BottomCenter.align(size, space, direction)
        var top = (bottom.y - padding).coerceAtLeast(0)
        val right = bottom.x + size.width
        val occupied = handles.mapNotNull { handle ->
            val dx = handle.anchor.x - handle.anchor.x.coerceIn(bottom.x.toFloat(), right.toFloat())
            if (dx * dx >= radius * radius) return@mapNotNull null
            val reach = sqrt(radius * radius - dx * dx)
            val center = handle.anchor.y + stem
            (center - reach) to (center + reach)
        }
        for ((handleTop, handleBottom) in occupied.sortedByDescending { it.second }) {
            if (top < handleBottom && top + size.height > handleTop) {
                top = floor(handleTop - size.height).toInt().coerceAtLeast(0)
            }
        }
        bottom.copy(y = top)
    }
}

@Composable
internal fun SelectionHandles(
    handles: Map<SelectionEnd, SelectionHandlePosition>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    if (handles.isEmpty()) return
    Canvas(modifier) {
        handles.values.forEach { handle ->
            val center = handle.anchor + Offset(0f, handleStem.toPx())
            drawLine(color, handle.anchor, center, strokeWidth = Dimens.strokeThick.toPx())
            drawCircle(color, handleRadius.toPx(), center)
        }
    }
}

/** 父节点固定在整页坐标系，拖动时手柄换行也不会改变指针的坐标原点。 */
internal fun Modifier.dragSelectionHandles(
    handles: State<Map<SelectionEnd, SelectionHandlePosition>>,
    onMove: (SelectionEnd, Offset) -> Unit,
): Modifier = pointerInput(Unit) {
    val stem = handleStem.toPx()
    val touchRadius = handleTouchRadius.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.isConsumed) return@awaitEachGesture
        val hit = handles.value.entries.minByOrNull { (_, handle) ->
            (down.position - handle.anchor - Offset(0f, stem)).getDistance()
        } ?: return@awaitEachGesture
        val handle = hit.value
        if ((down.position - handle.anchor - Offset(0f, stem)).getDistance() > touchRadius) {
            return@awaitEachGesture
        }
        // 手柄上起手由这一层独占，翻页和点空白取消选区都交给其他触点。
        down.consume()
        val origin = Offset(handle.anchor.x, handle.lineCenterY)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (change.isConsumed) break
            change.consume()
            if (!change.pressed) break
            if (change.position != change.previousPosition) {
                onMove(hit.key, origin + change.position - down.position)
            }
        }
    }
}
