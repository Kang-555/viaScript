package com.ts2mp4.converter.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.ts2mp4.converter.MainUiState
import com.ts2mp4.converter.PendingDecision
import com.ts2mp4.converter.model.AudioProbe
import com.ts2mp4.converter.model.JobProgress
import com.ts2mp4.converter.model.JobStatus
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.PersistedJobState
import com.ts2mp4.converter.model.ProbeResult
import com.ts2mp4.converter.model.ProcessingMode
import com.ts2mp4.converter.model.ProgressStage
import com.ts2mp4.converter.model.SegmentEncryption
import com.ts2mp4.converter.model.SourceItem

private val previewSources = listOf(
    SourceItem(
        uri = "content://preview/segment-1",
        name = "lesson_001.ts",
        size = 48_321_920,
        order = 0,
        probeResult = ProbeResult("h264", 1920, 1080, 30.0, listOf(AudioProbe("aac", 2, 48_000))),
    ),
    SourceItem(
        uri = "content://preview/segment-2",
        name = "这是一段用于检查超长文件名省略效果的视频分片_0002.ts",
        size = 52_144_128,
        order = 1,
        probeResult = ProbeResult("h264", 1920, 1080, 30.0, listOf(AudioProbe("aac", 2, 48_000))),
        encryptionInfo = SegmentEncryption("content://preview/key", "00000000000000000000000000000002"),
    ),
)

private val previewActions = MainScreenActions()

@Preview(name = "Empty · 360", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun EmptyPreview() {
    TsToMp4Theme { MainScreenContent(MainUiState(), previewActions) }
}

@Preview(name = "Imported · 411", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun ImportedPreview() {
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(sources = previewSources, outputTreeUri = "content://preview/output", outputName = "lesson.mp4"),
            previewActions,
        )
    }
}

@Preview(name = "AES expanded", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun AesPreview() {
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(sources = previewSources, manualAes = true, keyUri = "content://preview/key", ivHex = "00000000000000000000000000000000"),
            previewActions,
        )
    }
}

@Preview(name = "Processing", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun ProcessingPreview() {
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(
                sources = previewSources,
                outputTreeUri = "content://preview/output",
                outputName = "lesson.mp4",
                busy = true,
                jobState = PersistedJobState(
                    jobId = "preview",
                    status = JobStatus.Processing,
                    progress = JobProgress(ProgressStage.Merging, 61, 100, "lesson_002.ts", 74_000),
                    logs = listOf("Input checked", "Writing video and audio packets", "Processed segment 2 of 8"),
                ),
            ),
            previewActions,
        )
    }
}

@Preview(name = "Completed · Dark", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun CompletedDarkPreview() {
    TsToMp4Theme(darkTheme = true) {
        MainScreenContent(
            MainUiState(
                sources = previewSources,
                outputTreeUri = "content://preview/output",
                outputName = "lesson.mp4",
                jobState = PersistedJobState(
                    jobId = "preview",
                    status = JobStatus.Completed,
                    progress = JobProgress(ProgressStage.Saving, 100, 100, elapsedTimeMs = 93_000),
                    outputUri = "content://preview/output/lesson.mp4",
                    logs = listOf("Output verified", "Completed: lesson.mp4"),
                ),
            ),
            previewActions,
        )
    }
}

@Preview(name = "Failed", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun FailedPreview() {
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(
                sources = previewSources,
                outputTreeUri = "content://preview/output",
                jobState = PersistedJobState(
                    jobId = "preview",
                    status = JobStatus.Failed,
                    progress = JobProgress(ProgressStage.Verifying, 78, 100, elapsedTimeMs = 42_000),
                    error = "The output file could not be verified.",
                    logs = listOf("Muxing stopped", "Output verification failed"),
                ),
            ),
            previewActions,
        )
    }
}

@Preview(name = "Compatibility dialog", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun CompatibilityDialogPreview() {
    val job = MergeJob("preview", previewSources, "content://preview/output", "lesson.mp4", ProcessingMode.PreserveCodec)
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(sources = previewSources, pendingDecision = PendingDecision.Compatibility(job, "HEVC · AC-3")),
            previewActions,
        )
    }
}

@Preview(name = "Tablet · English", widthDp = 840, heightDp = 900, locale = "en", showBackground = true)
@Composable
private fun TabletEnglishPreview() {
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(sources = previewSources, outputTreeUri = "content://preview/output", outputName = "merged-video.mp4"),
            previewActions,
        )
    }
}

@Preview(
    name = "Landscape · 1.3x font",
    widthDp = 891,
    heightDp = 411,
    fontScale = 1.3f,
    locale = "zh-rCN",
    showBackground = true,
)
@Composable
private fun LandscapeLargeFontPreview() {
    TsToMp4Theme {
        MainScreenContent(
            MainUiState(
                sources = previewSources,
                outputTreeUri = "content://preview/output",
                outputName = "长文件名与横屏大字体布局检查.mp4",
            ),
            previewActions,
        )
    }
}
