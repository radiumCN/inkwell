package com.radium.inkwell.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.radium.inkwell.reader.render.SelectionHandlePosition
import org.junit.Test
import kotlin.test.assertEquals

class SelectionToolbarAlignmentTest {
    private fun place(vararg handles: SelectionHandlePosition) = selectionToolbarAlignment(
        handles.toList(), bottomPadding = 40.dp, density = Density(1f),
    ).align(IntSize(180, 60), IntSize(360, 720), LayoutDirection.Ltr)

    private fun handle(x: Float, y: Float) = SelectionHandlePosition(Offset(x, y), y - 12f)

    @Test
    fun `stays at the bottom when both handle touch areas are clear`() {
        assertEquals(IntOffset(90, 620), place(handle(150f, 420f), handle(60f, 646f)))
    }

    @Test
    fun `moves above the selected line and the handle that the bottom toolbar would cover`() {
        assertEquals(IntOffset(90, 646 - 24 - 60), place(handle(180f, 646f)))
    }

    @Test
    fun `also clears the other handle when moving up`() {
        assertEquals(IntOffset(90, 590 - 24 - 60), place(handle(120f, 590f), handle(240f, 646f)))
    }
}
