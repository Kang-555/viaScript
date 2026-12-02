package com.ts2mp4.converter.ui

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ts2mp4.converter.MainUiState
import com.ts2mp4.converter.PendingDecision
import com.ts2mp4.converter.model.JobProgress
import com.ts2mp4.converter.model.JobStatus
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.PersistedJobState
import com.ts2mp4.converter.model.ProcessingMode
import com.ts2mp4.converter.model.ProgressStage
import com.ts2mp4.converter.model.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainScreenUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sources = listOf(
        SourceItem("content://test/1", "clip_001.ts", 100, 0),
        SourceItem("content://test/2", "clip_002.ts", 100, 1),
    )

    @Test
    fun importActionsKeepTheirCallbacks() {
        var addClicks = 0
        var folderClicks = 0
        composeRule.setContent {
            TsToMp4Theme {
                MainScreenContent(
                    MainUiState(),
                    MainScreenActions(
                        onAddFiles = { addClicks++ },
                        onChooseFolder = { folderClicks++ },
                    ),
                )
            }
        }

        composeRule.onNodeWithTag(UiTestTags.ADD_FILES).assertHasClickAction().performClick()
        composeRule.onNodeWithTag(UiTestTags.CHOOSE_FOLDER).assertHasClickAction().performClick()
        assertEquals(1, addClicks)
        assertEquals(1, folderClicks)
    }

    @Test
    fun sourceActionsKeepOrderingCallbacks() {
        var reverseClicks = 0
        var clearClicks = 0
        var move: Pair<Int, Int>? = null
        composeRule.setContent {
            TsToMp4Theme {
                MainScreenContent(
                    MainUiState(sources = sources),
                    MainScreenActions(
                        onReverse = { reverseClicks++ },
                        onClear = { clearClicks++ },
                        onMove = { from, to -> move = from to to },
                    ),
                )
            }
        }

        composeRule.onNodeWithTag(UiTestTags.moveDown(0)).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.REVERSE).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CLEAR).performScrollTo().performClick()
        assertEquals(1, reverseClicks)
        assertEquals(1, clearClicks)
        assertEquals(0 to 1, move)
    }

    @Test
    fun busyStateKeepsMutatingActionsDisabled() {
        composeRule.setContent {
            TsToMp4Theme {
                MainScreenContent(
                    MainUiState(
                        sources = sources,
                        outputTreeUri = "content://test/output",
                        busy = true,
                        jobState = PersistedJobState(
                            "job",
                            JobStatus.Processing,
                            JobProgress(ProgressStage.Merging, 1, 2),
                        ),
                    ),
                    MainScreenActions(),
                )
            }
        }

        composeRule.onNodeWithTag(UiTestTags.ADD_FILES).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.REVERSE).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.CONTENT, useUnmergedTree = true).performScrollToIndex(5)
        composeRule.onNodeWithTag(UiTestTags.CHOOSE_OUTPUT).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.START).assertIsNotEnabled()
    }

    @Test
    fun compatibilityDialogKeepsTranscodeCallback() {
        var transcodeClicks = 0
        val job = MergeJob("job", sources, "content://test/output", "merged.mp4", ProcessingMode.PreserveCodec)
        composeRule.setContent {
            TsToMp4Theme {
                MainScreenContent(
                    MainUiState(sources = sources, pendingDecision = PendingDecision.Compatibility(job, "HEVC")),
                    MainScreenActions(onCompatibilityTranscode = { transcodeClicks++ }),
                )
            }
        }

        composeRule.onNodeWithTag(UiTestTags.COMPAT_TRANSCODE).performClick()
        assertEquals(1, transcodeClicks)
    }
}
