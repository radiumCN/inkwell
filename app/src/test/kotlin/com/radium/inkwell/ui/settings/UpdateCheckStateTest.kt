package com.radium.inkwell.ui.settings

import com.radium.inkwell.data.prefs.updateCheckTarget
import com.radium.inkwell.ui.components.requestDialogDismissal
import com.radium.inkwell.update.DirectInstall
import com.radium.inkwell.update.ReleaseNoteEntry
import com.radium.inkwell.update.UpdateChannel
import com.radium.inkwell.update.UpdateDownloadState
import com.radium.inkwell.update.UpdateInfo
import com.radium.inkwell.update.UpdateSource
import com.radium.inkwell.update.sameArtifact
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class UpdateCheckStateTest {
    @Test
    fun `download failure and ready states stay with the initiating source and channel`() {
        val beta = updateCheckTarget(UpdateSource.GITHUB, UpdateChannel.BETA)
        val stable = updateCheckTarget(UpdateSource.GITHUB, UpdateChannel.STABLE)
        val server = updateCheckTarget(UpdateSource.SERVER, UpdateChannel.BETA)
        // 从 GitHub 受限提示进入单次中转下载，重新打开设置时仍归属于用户所选的 GitHub 渠道。
        val mirror = DirectInstall("https://mirror.example/app.apk", "ab".repeat(32), 100L, "app.apk")
        val info = UpdateInfo("1.2.3-beta.1", "", isPrerelease = true, directInstall = mirror)
        val states = listOf(
            UpdateDownloadState.Downloading(1L, beta, info, 0.3f),
            UpdateDownloadState.Failed(beta, info, "网络断开", 0.3f),
            UpdateDownloadState.ReadyToInstall(beta, info, File("app.apk")),
        )
        for (state in states) {
            assertSame(UpdateDownloadState.Idle, state.forTarget(stable))
            assertSame(UpdateDownloadState.Idle, state.forTarget(server))
            assertSame(state, state.forTarget(beta))
        }
    }

    @Test
    fun `loading dialogs only dismiss for enabled background tasks`() {
        var backgrounded = 0
        assertFalse(requestDialogDismissal(dismissEnabled = true, confirmLoading = true, onDismissWhileLoading = null))
        assertFalse(requestDialogDismissal(dismissEnabled = false, confirmLoading = true) { backgrounded++ })
        assertTrue(requestDialogDismissal(dismissEnabled = true, confirmLoading = false) { backgrounded++ })
        assertEquals(0, backgrounded)
        assertTrue(requestDialogDismissal(dismissEnabled = true, confirmLoading = true) { backgrounded++ })
        assertEquals(1, backgrounded)
    }

    @Test
    fun `installer and permission page errors allow retry and only success clears the prompt`() {
        assertNotNull(updateInstallError { throw RuntimeException("No activity found") })
        assertNotNull(updateInstallError { throw SecurityException("Activity disabled") })
        assertTrue(assertNotNull(updateInstallError { false }).contains("安装未知应用"))
        assertNull(updateInstallError { true })
        assertFailsWith<CancellationException> { updateInstallError { throw CancellationException() } }
    }

    @Test
    fun `sameArtifact matches refreshed changelog for same build and rejects newer build`() {
        val a = DirectInstall("https://mirror.example/beta", "aa".repeat(32), 100L, "beta3.apk")
        val b = DirectInstall("https://mirror.example/beta", "bb".repeat(32), 120L, "beta5.apk")
        val ready = UpdateInfo("0.6.9-beta.3", "old", isPrerelease = true, directInstall = a)
        val refreshedSame = ready.copy(
            changelog = listOf(ReleaseNoteEntry("0.6.9-beta.3", "new")),
        )
        val newer = UpdateInfo("0.6.9-beta.5", "b5", isPrerelease = true, directInstall = b)
        assertTrue(ready.sameArtifact(refreshedSame))
        assertFalse(ready.sameArtifact(newer))
        assertFalse(ready.sameArtifact(null))
    }
}
