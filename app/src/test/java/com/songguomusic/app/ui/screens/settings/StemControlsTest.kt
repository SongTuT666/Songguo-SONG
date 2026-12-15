package com.songguomusic.app.ui.screens.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.songguomusic.app.ai.StemModel
import com.songguomusic.app.ai.StemResources
import org.junit.Assert.*
import org.junit.Test

class StemControlsTest {
    private val empty = StemResources.State(available = true)

    @Test fun emptyOffersDownloadAndImportOnAnyNetwork() {
        val controls = empty.controls(confirm = true, pickerFailed = false)
        assertEquals(StemAction.DOWNLOAD, controls.primary)
        assertEquals(StemAction.IMPORT, controls.secondary)
        assertNull(controls.extra)
        assertEquals("约 42 MB", controls.detail)
        assertEquals("下载并开启增强", controls.primary.description)
        assertEquals("继续下载并开启增强", StemAction.RESUME.description)
        assertEquals("重试下载并开启增强", StemAction.RETRY.description)
        assertTrue(empty.controls(false, true).detail.contains("文件"))
    }

    @Test fun readyKeepsResourcesWhenDisabledAndConfirmIsNeverInTrashSlot() {
        for (enabled in listOf(false, true)) {
            val ready = empty.copy(ready = true, enabled = enabled)
            assertEquals(StemAction.REMOVE, ready.controls(false, false).primary)
            assertEquals(StemModel.installedSize, ready.controls(false, false).detail)
            val question = ready.controls(true, false)
            assertEquals(StemModel.installedSize, question.detail)
            assertEquals(StemAction.CANCEL, question.primary)
            assertEquals(StemAction.CONFIRM, question.secondary)
            assertNull(question.extra)
        }
    }

    @Test fun folderAndDownloadStayDistinctAcrossCoverAndGlassChanges() {
        for (light in listOf(false, true)) {
            for (cover in listOf(Color.Red, Color.Blue, Color.White)) {
                val folder = StemAction.IMPORT.iconColor(light, cover, false)
                val cloud = StemAction.DOWNLOAD.iconColor(light, cover, false)
                assertTrue(folder.red > folder.blue && cloud.blue > cloud.red)
                for (action in StemAction.entries) {
                    val idle = action.iconColor(light, cover, false)
                    val pressed = action.iconColor(light, cover, true)
                    assertTrue(if (light) pressed.luminance() < idle.luminance()
                        else pressed.luminance() > idle.luminance())
                    assertNotEquals(idle, action.iconColor(light, Color.Green, false))
                }
            }
        }
    }

    @Test fun progressTakesPriorityOverStaleConfirmation() {
        val busy = empty.copy(busy = true, percent = 55, label = "正在下载 AI 资源", cancellable = true)
        val controls = busy.controls(true, false)
        assertEquals(StemAction.PAUSE, controls.primary)
        assertNull(controls.secondary)
        assertNull(controls.extra)
        assertTrue(controls.detail.contains("55%"))
        assertEquals(StemAction.CHECKING, busy.copy(cancellable = false).controls(false, false).primary)
    }

    @Test fun pausedResumesAndPartialErrorsStayRecoverable() {
        // The byte range is odd. Progress uses completed whole percents, as the downloader does.
        val partial = empty.copy(partial = (StemModel.SCNET_CKPT_BYTES + 1) / 2)
        assertTrue(empty.copy(partial = partial.partial - 1).controls(false, false).detail.contains("49%"))
        val controls = partial.controls(false, false)
        assertEquals(StemAction.RESUME, controls.primary)
        assertTrue(controls.detail.contains("50%"))
        assertEquals(StemAction.IMPORT, controls.secondary)
        assertEquals(StemAction.DISCARD, controls.extra)
        assertEquals(StemAction.CONFIRM, partial.controls(true, false).secondary)
        val failed = empty.copy(error = true, label = "资源读取失败")
        assertEquals(StemAction.RETRY, failed.controls(false, false).primary)
        assertEquals(failed.label, failed.controls(false, false).detail)
        assertEquals(StemAction.RESUME, failed.copy(partial = 123).controls(false, false).primary)
    }
}
