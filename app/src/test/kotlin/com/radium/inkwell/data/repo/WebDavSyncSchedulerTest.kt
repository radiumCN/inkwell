package com.radium.inkwell.data.repo

import com.radium.inkwell.data.prefs.WebDavConfig
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebDavSyncSchedulerTest {

    @Test
    fun `未配置 WebDAV 时不注册任务`() {
        assertFalse(WebDavSyncScheduler.shouldSchedule(WebDavConfig()))
        assertFalse(
            WebDavSyncScheduler.shouldSchedule(
                WebDavConfig(url = "https://dav.example.test", username = "user", autoSync = false),
            ),
        )
    }

    @Test
    fun `已配置且开启自动同步时注册任务`() {
        assertTrue(
            WebDavSyncScheduler.shouldSchedule(
                WebDavConfig(url = "https://dav.example.test", username = "user"),
            ),
        )
    }

    @Test
    fun `URL 和用户名都必填`() {
        assertFalse(WebDavSyncScheduler.shouldSchedule(WebDavConfig(username = "user")))
        assertFalse(WebDavSyncScheduler.shouldSchedule(WebDavConfig(url = "https://dav.example.test")))
    }
}
