package com.radium.inkwell.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.SelectionHandlePosition
import com.radium.inkwell.ui.components.Dimens
import kotlin.math.floor
import kotlin.math.sqrt

private val handleTouchRadius = Dimens.touchTarget / 2

/** 按实际工具条尺寸避开手柄触区和对应的选文行。大字时一行可能比手柄触区还高。 */
internal fun selectionToolbarAlignment(
    handles: Collection<SelectionHandlePosition>,
    bottomPadding: Dp,
    density: Density,
): Alignment = with(density) {
    val padding = bottomPadding.roundToPx()
    val centerOffset = Dimens.selectionHandleCenterOffset.toPx()
    val radius = handleTouchRadius.toPx()
    Alignment { size, space, direction ->
        val bottom = Alignment.BottomCenter.align(size, space, direction)
        var top = (bottom.y - padding).coerceAtLeast(0)
        val right = bottom.x + size.width
        val occupied = handles.mapNotNull { handle ->
            val dx = handle.anchor.x - handle.anchor.x.coerceIn(bottom.x.toFloat(), right.toFloat())
            if (dx * dx >= radius * radius) return@mapNotNull null
            val reach = sqrt(radius * radius - dx * dx)
            val center = handle.anchor.y + centerOffset
            // 手柄锚在行底，直接挪到触区上沿会盖住刚选中的文字。
            val lineTop = 2 * handle.lineCenterY - handle.anchor.y
            minOf(lineTop, center - reach) to (center + reach)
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
    val density = LocalDensity.current
    val drop = remember(density) {
        with(density) {
            val radius = Dimens.selectionHandleWidth.toPx() / 2f
            val center = Dimens.selectionHandleCenterOffset.toPx()
            val circle = Rect(-radius, center - radius, radius, center + radius)
            Path().apply {
                moveTo(0f, 0f)
                cubicTo(radius / 2f, center / 2f, radius, center / 2f, radius, center)
                arcTo(circle, 0f, 180f, forceMoveTo = false)
                cubicTo(-radius, center / 2f, -radius / 2f, center / 2f, 0f, 0f)
                close()
            }
        }
    }
    Canvas(modifier) {
        handles.values.forEach { handle ->
            translate(handle.anchor.x, handle.anchor.y) {
                drawPath(drop, color)
            }
        }
    }
}

/** 父节点固定在整页坐标系，拖动时手柄换行也不会改变指针的坐标原点。 */
internal fun Modifier.dragSelectionHandles(
    handles: State<Map<SelectionEnd, SelectionHandlePosition>>,
    onMove: (SelectionEnd, Offset) -> Unit,
): Modifier = pointerInput(Unit) {
    val centerOffset = Offset(0f, Dimens.selectionHandleCenterOffset.toPx())
    val touchRadius = handleTouchRadius.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.isConsumed) return@awaitEachGesture
        val hit = handles.value.entries.minByOrNull { (_, handle) ->
            (down.position - handle.anchor - centerOffset).getDistance()
        } ?: return@awaitEachGesture
        val handle = hit.value
        if ((down.position - handle.anchor - centerOffset).getDistance() > touchRadius) {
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
