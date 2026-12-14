package com.radium.inkwell.data.repo

import com.radium.inkwell.core.webdav.BackupReplaceRule
import com.radium.inkwell.data.db.entity.ReplaceRuleEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

class SyncedRowsTest {
    @Test fun `newer local rule deletion survives a stale snapshot`() {
        val rule = ReplaceRuleEntity(id = "r", name = "净化", pattern = "广告", updatedAt = 200, deleted = true)
        assertNull(applySyncedRule(rule, BackupReplaceRule(id = "r", name = "旧规则", pattern = "广告", updatedAt = 100)))
    }

    @Test fun `simplified selection rules restore their match mode while legacy rules match original text`() {
        val backup = BackupReplaceRule(id = "r", name = "净化", pattern = "", simplifiedPattern = "后记", bookId = "book")
        val restored = assertNotNull(applySyncedRule(null, backup))
        assertEquals("后记", restored.pattern)
        assertEquals(true, restored.matchSimplified)
        val legacy = assertNotNull(applySyncedRule(null, backup.copy(pattern = "後記", simplifiedPattern = null)))
        assertEquals("後記", legacy.pattern)
        assertEquals(false, legacy.matchSimplified)
    }

    @Test fun `equal revision fills only the missing term on the upgraded device`() {
        val local = ReplaceRuleEntity(id = "r", name = "本机", pattern = "", updatedAt = 100, enabled = false)
        val merged = BackupReplaceRule(id = "r", name = "远端", pattern = "", simplifiedPattern = "后记", updatedAt = 100)
        val repaired = local.copy(pattern = "后记", matchSimplified = true)
        assertEquals(repaired, applySyncedRule(local, merged))
        assertNull(applySyncedRule(repaired, merged))
        assertNull(applySyncedRule(local.copy(pattern = "原文"), merged))
        assertNull(applySyncedRule(local.copy(updatedAt = 101, deleted = true), merged))
    }
}
