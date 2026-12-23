package com.radium.inkwell.data.repo

import com.radium.inkwell.data.prefs.WebDavConfig
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebDavSyncSchedulerTest {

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
