package com.radium.inkwell.ui.settings

import com.radium.inkwell.data.repo.TranslationModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TranslationModelGroupsTest {
    @Test
    fun `已下载模型优先但外部运行库模型不会混入书内模型`() {
        val downloaded = setOf(TranslationModel.MIMO, TranslationModel.HY_MT2)
        val groups = translationModelGroups(downloaded)
        val supported = groups.first().second
        assertEquals(TranslationModel.MIMO, supported.first())
        assertTrue(supported.all { it.supportsReader })
        assertTrue(groups.last().second.all { !it.supportsReader })
        assertEquals(TranslationModel.entries.sortedBy { it.name }, groups.flatMap { it.second }.sortedBy { it.name })
        assertEquals(supported.drop(1).sortedBy { it.sizeBytes }, supported.drop(1))
    }
}
