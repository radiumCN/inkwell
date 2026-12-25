package com.radium.inkwell.data.repo

import com.radium.inkwell.data.prefs.WebDavConfig
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebDavSyncSchedulerTest {

    @Test
    fun `自动同步在编码内存退避期间跳过`() {
        val now = 1_000_000L
        val base = WebDavConfig(url = "https://dav.example.test", username = "user")
        assertTrue(shouldRunAutoWebDavSync(base, now + AUTO_SYNC_MIN_INTERVAL_MS))
        assertFalse(
            shouldRunAutoWebDavSync(
                base.copy(autoSyncBackoffUntil = now + 1), now,
            ),
        )
        assertTrue(
            shouldRunAutoWebDavSync(
                base.copy(autoSyncBackoffUntil = now - 1), now + AUTO_SYNC_MIN_INTERVAL_MS,
            ),
        )
        assertFalse(
            shouldRunAutoWebDavSync(
                base.copy(lastSyncAt = now), now + AUTO_SYNC_MIN_INTERVAL_MS - 1,
            ),
        )
        assertFalse(
            shouldRunAutoWebDavSync(
                base.copy(autoSync = false), now + AUTO_SYNC_MIN_INTERVAL_MS,
            ),
        )
    }

    @Test
    fun `退避期内不注册后台调度任务并取消旧任务`() {
        val now = 1_000_000L
        val backedOff = WebDavConfig(
            url = "https://dav.example.test",
            username = "user",
            autoSyncBackoffUntil = now + 1,
        )
        assertFalse(WebDavSyncScheduler.shouldSchedule(backedOff, now))
        assertTrue(WebDavSyncScheduler.shouldCancel(backedOff, now))
        assertTrue(WebDavSyncScheduler.shouldSchedule(backedOff, now + 1))
        assertFalse(WebDavSyncScheduler.shouldCancel(backedOff, now + 1))
    }

    @Test
    fun `未配置 WebDAV 时不注册任务`() {
        assertFalse(WebDavSyncScheduler.shouldSchedule(WebDavConfig()))
        assertTrue(WebDavSyncScheduler.shouldCancel(WebDavConfig()))
        val configuredButDisabled = WebDavConfig(url = "https://dav.example.test", username = "user", autoSync = false)
        assertFalse(
            WebDavSyncScheduler.shouldSchedule(configuredButDisabled),
        )
        assertTrue(WebDavSyncScheduler.shouldCancel(configuredButDisabled))
    }

    @Test
    fun `已配置且开启自动同步时注册任务`() {
        val configured = WebDavConfig(url = "https://dav.example.test", username = "user")
        assertTrue(WebDavSyncScheduler.shouldSchedule(configured))
        assertFalse(WebDavSyncScheduler.shouldCancel(configured))
    }

    @Test
    fun `URL 和用户名都必填`() {
        assertFalse(WebDavSyncScheduler.shouldSchedule(WebDavConfig(username = "user")))
        assertFalse(WebDavSyncScheduler.shouldSchedule(WebDavConfig(url = "https://dav.example.test")))
    }
}
