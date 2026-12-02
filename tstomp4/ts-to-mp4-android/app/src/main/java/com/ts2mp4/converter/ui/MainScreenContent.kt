package com.ts2mp4.converter.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ts2mp4.converter.MainUiState
import com.ts2mp4.converter.PendingDecision
import com.ts2mp4.converter.R
import com.ts2mp4.converter.model.JobStatus
import com.ts2mp4.converter.model.OutputContainer
import com.ts2mp4.converter.model.PersistedJobState
import com.ts2mp4.converter.model.ProgressStage
import com.ts2mp4.converter.model.SourceItem

internal data class MainScreenActions(
    val onAddFiles: () -> Unit = {},
    val onChooseFolder: () -> Unit = {},
    val onChooseOutput: () -> Unit = {},
    val onChooseKey: () -> Unit = {},
    val onSetManualAes: (Boolean) -> Unit = {},
    val onSetIv: (String) -> Unit = {},
    val onReverse: () -> Unit = {},
    val onClear: () -> Unit = {},
    val onMove: (Int, Int) -> Unit = { _, _ -> },
    val onSetOutputName: (String) -> Unit = {},
    val onSetContainer: (OutputContainer) -> Unit = {},
    val onRequestStart: () -> Unit = {},
    val onCancelJob: () -> Unit = {},
    val onReset: () -> Unit = {},
    val onDismissError: () -> Unit = {},
    val onDismissDecision: () -> Unit = {},
    val onSkipDamaged: () -> Unit = {},
    val onPreserveCodec: () -> Unit = {},
    val onCompatibilityTranscode: () -> Unit = {},
    val onCopyLog: (String) -> Unit = {},
    val onShareLog: (String) -> Unit = {},
    val onPlayOutput: (String) -> Unit = {},
    val onShareOutput: (String) -> Unit = {},
)

internal object UiTestTags {
    const val CONTENT = "main_content"
    const val ADD_FILES = "add_files"
    const val CHOOSE_FOLDER = "choose_folder"
    const val REVERSE = "reverse_sources"
    const val CLEAR = "clear_sources"
    const val CHOOSE_OUTPUT = "choose_output"
    const val START = "start_merge"
    const val COMPAT_TRANSCODE = "compat_transcode"
    fun moveUp(index: Int) = "move_up_$index"
    fun moveDown(index: Int) = "move_down_$index"
    fun outputFormat(container: OutputContainer) = "output_format_${container.name.lowercase()}"
}

private enum class StepVisualState { Active, Complete, Upcoming }

@Composable
internal fun MainScreenContent(
    state: MainUiState,
    actions: MainScreenActions,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { scaffoldPadding ->
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.20f),
                        0.30f to MaterialTheme.colorScheme.background,
                    ),
                ),
        ) {
            LazyColumn(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .testTag(UiTestTags.CONTENT)
                    .padding(scaffoldPadding)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
                contentPadding = PaddingValues(
                    start = AppSpacing.md,
                    top = AppSpacing.lg,
                    end = AppSpacing.md,
                    bottom = AppSpacing.xl,
                ),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                item { BrandHeader() }

                item {
                    StepCard(
                        number = 1,
                        title = stringResource(R.string.step_import_title),
                        description = stringResource(R.string.step_import_description),
                        state = if (state.sources.isEmpty()) StepVisualState.Active else StepVisualState.Complete,
                    ) {
                        ImportButtons(state.busy, actions)
                        EncryptionPanel(state, actions)
                    }
                }

                item {
                    val stepState = when {
                        state.sources.isEmpty() -> StepVisualState.Upcoming
                        state.outputTreeUri != null && state.outputName.isNotBlank() -> StepVisualState.Complete
                        else -> StepVisualState.Active
                    }
                    StepCard(
                        number = 2,
                        title = stringResource(R.string.step_order_title),
                        description = stringResource(R.string.step_order_description),
                        state = stepState,
                    ) {
                        SourceSummary(state, actions)
                    }
                }

                itemsIndexed(state.sources, key = { _, item -> item.uri }) { index, item ->
                    SourceRow(
                        item = item,
                        index = index,
                        count = state.sources.size,
                        enabled = !state.busy,
                        onMove = actions.onMove,
                    )
                }

                item {
                    val stepState = when {
                        state.jobState?.status == JobStatus.Completed -> StepVisualState.Complete
                        state.outputTreeUri != null && state.sources.isNotEmpty() -> StepVisualState.Active
                        else -> StepVisualState.Upcoming
                    }
                    StepCard(
                        number = 3,
                        title = stringResource(R.string.step_merge_title),
                        description = stringResource(R.string.step_merge_description),
                        state = stepState,
                    ) {
                        OutputPanel(state, actions)
                    }
                }

                state.jobState?.let { job ->
                    item { JobCard(job, actions) }
                }
            }
        }
    }

    MainDialogs(state, actions)
}

@Composable
private fun BrandHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                modifier = Modifier.size(64.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primary,
                shadowElevation = 4.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_brand_convert_art),
                        contentDescription = stringResource(R.string.cd_app_icon),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(48.dp),
                    )
                }
            }
            Spacer(Modifier.width(AppSpacing.md))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                Text(
                    stringResource(R.string.app_tagline),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
            HeaderChip(stringResource(R.string.badge_local))
            HeaderChip(stringResource(R.string.badge_offline))
            HeaderChip(stringResource(R.string.badge_lossless))
        }
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        ) {
            Row(Modifier.padding(AppSpacing.sm), verticalAlignment = Alignment.Top) {
                Icon(
                    painterResource(R.drawable.ic_info),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(AppSpacing.xs))
                Text(
                    stringResource(R.string.lossless_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HeaderChip(label: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = AppSpacing.sm, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_check_circle),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(AppSpacing.xxs))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun StepCard(
    number: Int,
    title: String,
    description: String,
    state: StepVisualState,
    content: @Composable ColumnScope.() -> Unit,
) {
    val borderColor = when (state) {
        StepVisualState.Active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        StepVisualState.Complete -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
        StepVisualState.Upcoming -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    }
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = if (state == StepVisualState.Active) 3.dp else 1.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                StepBadge(number, state)
                Spacer(Modifier.width(AppSpacing.sm))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            content()
        }
    }
}

@Composable
private fun StepBadge(number: Int, state: StepVisualState) {
    val background = when (state) {
        StepVisualState.Active -> MaterialTheme.colorScheme.primary
        StepVisualState.Complete -> MaterialTheme.colorScheme.primaryContainer
        StepVisualState.Upcoming -> MaterialTheme.colorScheme.surfaceVariant
    }
    val foreground = when (state) {
        StepVisualState.Active -> MaterialTheme.colorScheme.onPrimary
        StepVisualState.Complete -> MaterialTheme.colorScheme.onPrimaryContainer
        StepVisualState.Upcoming -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(modifier = Modifier.size(36.dp), shape = CircleShape, color = background) {
        Box(contentAlignment = Alignment.Center) {
            if (state == StepVisualState.Complete) {
                Icon(
                    painterResource(R.drawable.ic_check_circle),
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(number.toString(), color = foreground, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ImportButtons(busy: Boolean, actions: MainScreenActions) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 440.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                ImportPrimaryButton(busy, actions.onAddFiles, Modifier.fillMaxWidth())
                ImportFolderButton(busy, actions.onChooseFolder, Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                ImportPrimaryButton(busy, actions.onAddFiles, Modifier.weight(1f))
                ImportFolderButton(busy, actions.onChooseFolder, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ImportPrimaryButton(busy: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Button(
        onClick = onClick,
        enabled = !busy,
        modifier = modifier.heightIn(min = 52.dp).testTag(UiTestTags.ADD_FILES),
        contentPadding = PaddingValues(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
    ) {
        Icon(painterResource(R.drawable.ic_add_file), contentDescription = null)
        Spacer(Modifier.width(AppSpacing.xs))
        Text(stringResource(R.string.add_files))
    }
}

@Composable
private fun ImportFolderButton(busy: Boolean, onClick: () -> Unit, modifier: Modifier) {
    OutlinedButton(
        onClick = onClick,
        enabled = !busy,
        modifier = modifier.heightIn(min = 52.dp).testTag(UiTestTags.CHOOSE_FOLDER),
        contentPadding = PaddingValues(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
    ) {
        Icon(painterResource(R.drawable.ic_folder), contentDescription = null)
        Spacer(Modifier.width(AppSpacing.xs))
        Text(stringResource(R.string.choose_folder))
    }
}

@Composable
private fun EncryptionPanel(state: MainUiState, actions: MainScreenActions) {
    Surface(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
    ) {
        Column(Modifier.padding(AppSpacing.sm), verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Icon(
                        painterResource(R.drawable.ic_lock),
                        contentDescription = stringResource(R.string.cd_encryption),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(AppSpacing.xs).size(20.dp),
                    )
                }
                Spacer(Modifier.width(AppSpacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.manual_aes), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.manual_aes_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(AppSpacing.xs))
                Switch(
                    checked = state.manualAes,
                    onCheckedChange = actions.onSetManualAes,
                    enabled = state.playlistUri == null && !state.busy,
                )
            }
            AnimatedVisibility(
                visible = state.manualAes,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    OutlinedButton(
                        onClick = actions.onChooseKey,
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(painterResource(R.drawable.ic_description), contentDescription = null)
                        Spacer(Modifier.width(AppSpacing.xs))
                        Text(if (state.keyUri == null) stringResource(R.string.choose_key) else stringResource(R.string.key_selected))
                    }
                    OutlinedTextField(
                        value = state.ivHex,
                        onValueChange = actions.onSetIv,
                        label = { Text(stringResource(R.string.iv_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !state.busy,
                    )
                }
            }
        }
    }
}

@Composable
private fun SourceSummary(state: MainUiState, actions: MainScreenActions) {
    if (state.sources.isEmpty()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        ) {
            Column(
                Modifier.padding(AppSpacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
            ) {
                Icon(
                    painterResource(R.drawable.ic_description),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
                Text(stringResource(R.string.empty_sources), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.empty_sources_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                pluralStringResource(
                    R.plurals.source_count,
                    state.sources.size,
                    state.sources.size,
                    formatBytes(state.sources.sumOf { it.size }),
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            if (state.playlistModified) {
                Text(
                    stringResource(R.string.playlist_modified),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
        FilledTonalButton(
            onClick = actions.onReverse,
            enabled = !state.busy,
            modifier = Modifier.testTag(UiTestTags.REVERSE),
        ) {
            Icon(painterResource(R.drawable.ic_swap_vert), contentDescription = null)
            Spacer(Modifier.width(AppSpacing.xs))
            Text(stringResource(R.string.reverse))
        }
        TextButton(
            onClick = actions.onClear,
            enabled = !state.busy,
            modifier = Modifier.testTag(UiTestTags.CLEAR),
        ) {
            Icon(painterResource(R.drawable.ic_delete), contentDescription = null)
            Spacer(Modifier.width(AppSpacing.xxs))
            Text(stringResource(R.string.clear))
        }
    }
}

@Composable
private fun SourceRow(
    item: SourceItem,
    index: Int,
    count: Int,
    enabled: Boolean,
    onMove: (Int, Int) -> Unit,
) {
    val threshold = 44.dp
    var dragY by remember(item.uri, index) { mutableFloatStateOf(0f) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(item.uri, index, enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragY = 0f },
                        onDragEnd = { dragY = 0f },
                        onDragCancel = { dragY = 0f },
                        onDrag = { change, amount ->
                            change.consume()
                            dragY += amount.y
                            val pixels = threshold.toPx()
                            if (dragY > pixels && index < count - 1) {
                                onMove(index, index + 1)
                                dragY = 0f
                            } else if (dragY < -pixels && index > 0) {
                                onMove(index, index - 1)
                                dragY = 0f
                            }
                        },
                    )
                }
                .padding(start = AppSpacing.sm, top = AppSpacing.sm, bottom = AppSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_drag_handle),
                contentDescription = stringResource(R.string.cd_drag_source, index + 1),
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(AppSpacing.xs))
            Surface(modifier = Modifier.size(32.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        (index + 1).toString(),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Spacer(Modifier.width(AppSpacing.sm))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                Text(
                    item.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyLarge,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs),
                ) {
                    MetadataBadge(formatBytes(item.size))
                    item.probeResult?.videoCodec?.let { MetadataBadge(it.uppercase()) }
                    item.probeResult?.takeIf { it.width > 0 }?.let { MetadataBadge("${it.width}×${it.height}") }
                    if (item.encryptionInfo != null) MetadataBadge("AES-128", emphasized = true)
                }
            }
            Column {
                IconButton(
                    onClick = { onMove(index, index - 1) },
                    enabled = enabled && index > 0,
                    modifier = Modifier.size(48.dp).testTag(UiTestTags.moveUp(index)),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_arrow_up),
                        contentDescription = stringResource(R.string.cd_move_up, index + 1),
                    )
                }
                IconButton(
                    onClick = { onMove(index, index + 1) },
                    enabled = enabled && index < count - 1,
                    modifier = Modifier.size(48.dp).testTag(UiTestTags.moveDown(index)),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_arrow_down),
                        contentDescription = stringResource(R.string.cd_move_down, index + 1),
                    )
                }
            }
        }
    }
}

@Composable
private fun MetadataBadge(label: String, emphasized: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = if (emphasized) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.60f),
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (emphasized) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OutputPanel(state: MainUiState, actions: MainScreenActions) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (state.outputTreeUri == null) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        },
    ) {
        Row(
            Modifier.padding(AppSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(if (state.outputTreeUri == null) R.drawable.ic_folder else R.drawable.ic_check_circle),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(AppSpacing.sm))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.output_location), style = MaterialTheme.typography.labelLarge)
                Text(
                    if (state.outputTreeUri == null) stringResource(R.string.choose_output) else stringResource(R.string.output_ready),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = actions.onChooseOutput,
                enabled = !state.busy,
                modifier = Modifier.testTag(UiTestTags.CHOOSE_OUTPUT),
                contentPadding = PaddingValues(horizontal = AppSpacing.sm, vertical = AppSpacing.xs),
            ) {
                Text(if (state.outputTreeUri == null) stringResource(R.string.select_output_action) else stringResource(R.string.change_output))
            }
        }
    }
    OutlinedTextField(
        value = state.outputName,
        onValueChange = actions.onSetOutputName,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.output_name)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_description), contentDescription = null) },
        singleLine = true,
        enabled = !state.busy,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
    ) {
        Text(
            stringResource(R.string.output_format),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        listOf(OutputContainer.Mp4, OutputContainer.Ts).forEach { option ->
            FilterChip(
                selected = state.container == option,
                onClick = { actions.onSetContainer(option) },
                enabled = !state.busy,
                label = { Text(option.label) },
                modifier = Modifier.testTag(UiTestTags.outputFormat(option)),
            )
        }
    }
    if (state.container == OutputContainer.Ts) {
        Text(
            stringResource(R.string.output_format_ts_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Button(
        onClick = actions.onRequestStart,
        enabled = state.sources.isNotEmpty() && !state.busy && !state.isRunning,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(UiTestTags.START),
        contentPadding = PaddingValues(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
    ) {
        if (state.busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(AppSpacing.xs))
        } else {
            Icon(
                painterResource(R.drawable.ic_brand_convert_art),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(AppSpacing.xs))
        }
        Text(stringResource(R.string.start_merge))
    }
}

@Composable
private fun JobCard(job: PersistedJobState, actions: MainScreenActions) {
    val container = when (job.status) {
        JobStatus.Completed -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        JobStatus.Failed -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
        JobStatus.Cancelled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surface
    }
    val accent = when (job.status) {
        JobStatus.Failed -> MaterialTheme.colorScheme.error
        JobStatus.Cancelled -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primary
    }
    ElevatedCard(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.elevatedCardColors(containerColor = container),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(statusIcon(job.status)),
                    contentDescription = statusContentDescription(job.status),
                    tint = accent,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(Modifier.width(AppSpacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(statusLabel(job.status, job.progress.stage), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.elapsed_time, formatElapsed(job.progress.elapsedTimeMs)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(R.string.progress_percent, job.progress.percent),
                    style = MaterialTheme.typography.titleLarge,
                    color = accent,
                )
            }
            LinearProgressIndicator(
                progress = { job.progress.percent / 100f },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            StageTracker(job.status, job.progress.stage, accent)
            job.progress.currentFile?.takeIf { it.isNotBlank() }?.let {
                Text(
                    stringResource(R.string.current_file, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            job.error?.let {
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.padding(AppSpacing.sm), verticalAlignment = Alignment.Top) {
                        Icon(
                            painterResource(R.drawable.ic_error),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(AppSpacing.xs))
                        Text(it, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (job.logs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(stringResource(R.string.technical_log), style = MaterialTheme.typography.labelLarge)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(148.dp)
                            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.72f), MaterialTheme.shapes.small)
                            .verticalScroll(rememberScrollState())
                            .padding(AppSpacing.sm),
                    ) {
                        Text(
                            job.logs.takeLast(12).joinToString("\n"),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            JobActions(job, actions)
        }
    }
}

@Composable
private fun StageTracker(status: JobStatus, current: ProgressStage, accent: Color) {
    val stages = listOf(
        ProgressStage.Checking to stringResource(R.string.stage_checking),
        ProgressStage.Decrypting to stringResource(R.string.stage_decrypting),
        ProgressStage.Merging to stringResource(R.string.stage_processing),
        ProgressStage.Verifying to stringResource(R.string.stage_verifying),
        ProgressStage.Saving to stringResource(R.string.stage_saving),
    )
    val currentIndex = when (current) {
        ProgressStage.Checking -> 0
        ProgressStage.Decrypting -> 1
        ProgressStage.Merging, ProgressStage.Transcoding -> 2
        ProgressStage.Verifying -> 3
        ProgressStage.Saving -> 4
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
        stages.forEachIndexed { index, (_, label) ->
            val reached = status == JobStatus.Completed || index <= currentIndex
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    modifier = Modifier.size(if (index == currentIndex && status != JobStatus.Completed) 12.dp else 9.dp),
                    shape = CircleShape,
                    color = if (reached) accent else MaterialTheme.colorScheme.outlineVariant,
                ) {}
                Spacer(Modifier.height(AppSpacing.xxs))
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (reached) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun JobActions(job: PersistedJobState, actions: MainScreenActions) {
    val log = job.logs.joinToString("\n")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
    ) {
        when (job.status) {
            JobStatus.Probing, JobStatus.Processing, JobStatus.Finalizing ->
                OutlinedButton(onClick = actions.onCancelJob) { Text(stringResource(R.string.cancel)) }
            JobStatus.Completed -> {
                Button(onClick = { job.outputUri?.let(actions.onPlayOutput) }) {
                    Icon(painterResource(R.drawable.ic_play), contentDescription = null)
                    Spacer(Modifier.width(AppSpacing.xxs))
                    Text(stringResource(R.string.play_output))
                }
                OutlinedButton(onClick = { job.outputUri?.let(actions.onShareOutput) }) {
                    Icon(painterResource(R.drawable.ic_share), contentDescription = null)
                    Spacer(Modifier.width(AppSpacing.xxs))
                    Text(stringResource(R.string.share_output))
                }
                TextButton(onClick = actions.onReset) {
                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = null)
                    Spacer(Modifier.width(AppSpacing.xxs))
                    Text(stringResource(R.string.again))
                }
            }
            else -> TextButton(onClick = actions.onReset) { Text(stringResource(R.string.close)) }
        }
    }
    if (job.logs.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
            TextButton(onClick = { actions.onCopyLog(log) }) {
                Icon(painterResource(R.drawable.ic_copy), contentDescription = null)
                Spacer(Modifier.width(AppSpacing.xxs))
                Text(stringResource(R.string.copy_log))
            }
            TextButton(onClick = { actions.onShareLog(log) }) {
                Icon(painterResource(R.drawable.ic_share), contentDescription = null)
                Spacer(Modifier.width(AppSpacing.xxs))
                Text(stringResource(R.string.share_log))
            }
        }
    }
}

@Composable
private fun MainDialogs(state: MainUiState, actions: MainScreenActions) {
    state.error?.let { error ->
        AlertDialog(
            onDismissRequest = actions.onDismissError,
            icon = {
                Icon(
                    painterResource(R.drawable.ic_error),
                    contentDescription = stringResource(R.string.cd_error),
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = { Text(stringResource(R.string.error_title)) },
            text = { DialogText(error) },
            confirmButton = { TextButton(onClick = actions.onDismissError) { Text(stringResource(R.string.ok)) } },
        )
    }

    when (val decision = state.pendingDecision) {
        is PendingDecision.Damaged -> AlertDialog(
            onDismissRequest = actions.onDismissDecision,
            icon = {
                Icon(
                    painterResource(R.drawable.ic_warning),
                    contentDescription = stringResource(R.string.cd_warning),
                    tint = MaterialTheme.colorScheme.tertiary,
                )
            },
            title = { Text(stringResource(R.string.damaged_title)) },
            text = {
                DialogText(
                    decision.failures.entries.joinToString("\n\n") { (uri, reason) ->
                        val name = decision.job.sources.firstOrNull { it.uri == uri }?.name ?: "segment"
                        "$name\n$reason"
                    },
                )
            },
            dismissButton = { TextButton(onClick = actions.onDismissDecision) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { Button(onClick = actions.onSkipDamaged) { Text(stringResource(R.string.skip_continue)) } },
        )
        is PendingDecision.Compatibility -> AlertDialog(
            onDismissRequest = actions.onDismissDecision,
            icon = {
                Icon(
                    painterResource(R.drawable.ic_info),
                    contentDescription = stringResource(R.string.cd_warning),
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text(stringResource(R.string.compatibility_title)) },
            text = { DialogText("${stringResource(R.string.compatibility_message)}\n\n${decision.summary}") },
            dismissButton = { TextButton(onClick = actions.onPreserveCodec) { Text(stringResource(R.string.preserve_codec)) } },
            confirmButton = {
                Button(
                    onClick = actions.onCompatibilityTranscode,
                    modifier = Modifier.testTag(UiTestTags.COMPAT_TRANSCODE),
                ) { Text(stringResource(R.string.compat_transcode)) }
            },
        )
        null -> Unit
    }
}

@Composable
private fun DialogText(value: String) {
    Box(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@DrawableRes
private fun statusIcon(status: JobStatus): Int = when (status) {
    JobStatus.Completed -> R.drawable.ic_check_circle
    JobStatus.Failed -> R.drawable.ic_error
    JobStatus.Cancelled -> R.drawable.ic_info
    else -> R.drawable.ic_brand_convert_art
}

@Composable
private fun statusContentDescription(status: JobStatus): String? = when (status) {
    JobStatus.Completed -> stringResource(R.string.cd_success)
    JobStatus.Failed -> stringResource(R.string.cd_error)
    else -> null
}

@Composable
private fun statusLabel(status: JobStatus, stage: ProgressStage): String = when (status) {
    JobStatus.Idle -> stringResource(R.string.status_idle)
    JobStatus.Probing -> stringResource(R.string.status_probing)
    JobStatus.AwaitingDecision -> stringResource(R.string.status_probing)
    JobStatus.Processing -> if (stage == ProgressStage.Transcoding) stringResource(R.string.status_transcoding) else stringResource(R.string.status_processing)
    JobStatus.Finalizing -> stringResource(R.string.status_finalizing)
    JobStatus.Completed -> stringResource(R.string.status_completed)
    JobStatus.Failed -> stringResource(R.string.status_failed)
    JobStatus.Cancelled -> stringResource(R.string.status_cancelled)
}

private val MainUiState.isRunning: Boolean
    get() = jobState?.status in setOf(JobStatus.Probing, JobStatus.Processing, JobStatus.Finalizing)

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

internal fun formatElapsed(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0) / 1_000
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%02d:%02d".format(minutes, seconds)
}
