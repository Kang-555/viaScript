package com.ts2mp4.converter.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.ts2mp4.converter.MainViewModel
import java.io.File

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        viewModel.addFiles(it)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        it?.let(viewModel::importFolder)
    }
    val outputPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        it?.let(viewModel::setOutputTree)
    }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(viewModel::setKey)
    }

    MainScreenContent(
        state = state,
        actions = MainScreenActions(
            onAddFiles = { filePicker.launch(arrayOf("*/*")) },
            onChooseFolder = { folderPicker.launch(null) },
            onChooseOutput = { outputPicker.launch(null) },
            onChooseKey = { keyPicker.launch(arrayOf("application/octet-stream", "text/plain")) },
            onSetManualAes = viewModel::setManualAes,
            onSetIv = viewModel::setIv,
            onReverse = viewModel::reverseSources,
            onClear = viewModel::clearSources,
            onMove = viewModel::moveSource,
            onSetOutputName = viewModel::setOutputName,
            onSetContainer = viewModel::setContainer,
            onRequestStart = viewModel::requestStart,
            onCancelJob = viewModel::cancelJob,
            onReset = viewModel::resetAfterCompletion,
            onDismissError = viewModel::dismissError,
            onDismissDecision = viewModel::dismissDecision,
            onSkipDamaged = viewModel::skipDamagedAndContinue,
            onPreserveCodec = viewModel::choosePreserveCodec,
            onCompatibilityTranscode = viewModel::chooseCompatibilityTranscode,
            onCopyLog = { copyLog(context, it) },
            onShareLog = { shareLog(context, it) },
            onPlayOutput = { openOutput(context, it, false) },
            onShareOutput = { openOutput(context, it, true) },
        ),
    )
}

private fun copyLog(context: Context, value: String) {
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("TS to MP4 log", value))
}

private fun shareLog(context: Context, value: String) {
    val directory = File(context.cacheDir, "logs").apply { mkdirs() }
    val file = File(directory, "ts2mp4-log.txt").apply { writeText(value, Charsets.UTF_8) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    context.startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            null,
        ),
    )
}

private fun openOutput(context: Context, uriValue: String, share: Boolean) {
    val uri = uriValue.toUri()
    val guessed = if (uriValue.endsWith(".ts", ignoreCase = true)) "video/mp2t" else "video/mp4"
    val mime = context.contentResolver.getType(uri)?.takeIf { it.startsWith("video/") } ?: guessed
    val intent = if (share) {
        Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
    } else {
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
    }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, null))
}
