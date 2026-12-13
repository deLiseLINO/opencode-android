package ai.opencode.feature.drawer.list

import ai.opencode.core.experiments.ExperimentalFeature
import ai.opencode.core.experiments.key
import ai.opencode.core.motion.AmbientClock
import ai.opencode.core.motion.MotionPhase
import ai.opencode.core.motion.MotionRole
import ai.opencode.core.motion.rememberReduceMotion
import ai.opencode.core.sharing.shared
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeRadius
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.core.ui.openCodeTapTarget
import ai.opencode.core.ui.rememberHighContrast
import ai.opencode.feature.drawer.InboxHomeLayout
import ai.opencode.feature.drawer.InboxHomeModel
import ai.opencode.feature.drawer.InboxHomeRow
import ai.opencode.feature.drawer.InboxHomeSection
import ai.opencode.feature.drawer.InboxSidebarRow
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.catchup.rememberTouchExplorationEnabled
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.friendlyName
import ai.opencode.server.model.OpenCodeProject
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Inbox Home's list: the desktop inbox's sections and cards, at a touch size. A tap opens a session
 * (or, while selecting, chooses it); a hold chooses it ([DrawerSelection]).
 */
@Composable
internal fun InboxHomeList(
    model: InboxHomeModel,
    layout: InboxHomeLayout,
    server: OpenCodeServer,
    minuteNow: Instant,
    secondNow: () -> Instant,
    catchUpCount: Int,
    checkedIDs: Set<String>,
    openingKey: String? = null,
    pinRecentToBottom: Boolean = true,
    listState: LazyListState,
    contentPadding: PaddingValues,
    select: (InboxHomeRow) -> Unit,
    pressed: (InboxHomeRow) -> Unit = {},
    held: (InboxHomeRow) -> Unit,
    toggle: (InboxHomeSection.Kind) -> Unit,
    openCatchUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val recentStart = remember(model, layout, catchUpCount, pinRecentToBottom) {
        if (pinRecentToBottom) recentHeaderIndex(model, layout, catchUpCount) else -1
    }
    val reduceMotion = rememberReduceMotion()
    val highContrast = rememberHighContrast()
    val checkedTint = checkedRowTint()
    val selectLabel = stringResource(R.string.drawer_row_select_action)
    val selectedText = stringResource(R.string.drawer_row_selected)
    val notSelectedText = stringResource(R.string.drawer_row_not_selected)
    val pinnedText = stringResource(R.string.drawer_row_pinned_state)
    val needsInputText = stringResource(R.string.drawer_inbox_needs_input)
    val workingText = stringResource(R.string.drawer_inbox_working)
    val failedText = stringResource(R.string.drawer_inbox_failed)
    val unreadText = stringResource(R.string.drawer_inbox_unread)
    val rowStrings = remember(selectLabel, selectedText, notSelectedText, pinnedText, needsInputText, workingText, failedText, unreadText) {
        InboxHomeRowStrings(
            selectLabel = selectLabel,
            selected = selectedText,
            notSelected = notSelectedText,
            pinned = pinnedText,
            needsInput = needsInputText,
            working = workingText,
            failed = failedText,
            unread = unreadText,
        )
    }
    val listMoving = remember(listState) { { listState.isScrollInProgress } }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val nowLabel = stringResource(R.string.drawer_age_now)
    val sampleMinutes = pluralStringResource(R.plurals.drawer_age_minutes, 88, 88)
    val ageColumnWidth = remember(density, textMeasurer, nowLabel, sampleMinutes) {
        val sampleWidth = with(density) {
            maxOf(
                textMeasurer.measure("88m", style = InboxHomeMetrics.ageStyle).size.width,
                textMeasurer.measure(sampleMinutes, style = InboxHomeMetrics.ageStyle).size.width,
                textMeasurer.measure(nowLabel, style = InboxHomeMetrics.ageStyle).size.width,
            ).toDp()
        }
        maxOf(InboxHomeMetrics.minAgeWidth, sampleWidth)
    }
    val hasSpinner = remember(model, layout, openingKey) {
        openingKey != null || model.sections.any { section ->
            section.shownRows(layout.isExpanded(section.kind)).any { it.status == InboxHomeRow.Status.Working }
        }
    }
    val spinnerActive = hasSpinner && !reduceMotion && !LocalDrawerHidden.current.value && !rememberTouchExplorationEnabled()
    val spinnerPhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spinnerActive) {
        if (!spinnerActive) {
            spinnerPhase.floatValue = 0f
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos {
                val t = (AmbientClock.mediaTime() / 1.8) % 1.0
                spinnerPhase.floatValue = (if (t < 0.0) t + 1.0 else t).toFloat()
            }
        }
    }
    val readSpinnerPhase = remember(spinnerPhase) { { spinnerPhase.floatValue } }
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = remember(recentStart, listState) {
            PinTailToBottom(recentStart) { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
        },
        modifier = modifier.fillMaxSize(),
    ) {
        if (catchUpCount > 0) {
            item(key = "inbox-home-catch-up", contentType = "catch-up") { InboxHomeCatchUpRow(catchUpCount, openCatchUp) }
        }
        model.sections.forEachIndexed { index, section ->
            section(
                section = section,
                showTopDivider = index > 0 || catchUpCount > 0,
                expanded = layout.isExpanded(section.kind),
                server = server,
                showsServers = model.showsServers,
                minuteNow = minuteNow,
                secondNow = secondNow,
                checkedIDs = checkedIDs,
                openingKey = openingKey,
                ageColumnWidth = ageColumnWidth,
                spinnerPhase = readSpinnerPhase,
                reduceMotion = reduceMotion,
                highContrast = highContrast,
                checkedTint = checkedTint,
                strings = rowStrings,
                isListMoving = listMoving,
                select = select,
                pressed = pressed,
                held = held,
                toggle = toggle,
            )
        }
    }
}

@Immutable
private data class InboxHomeRowStrings(
    val selectLabel: String,
    val selected: String,
    val notSelected: String,
    val pinned: String,
    val needsInput: String,
    val working: String,
    val failed: String,
    val unread: String,
)

private fun recentHeaderIndex(model: InboxHomeModel, layout: InboxHomeLayout, catchUpCount: Int): Int {
    var index = if (catchUpCount > 0) 1 else 0
    for (section in model.sections) {
        if (section.kind == InboxHomeSection.Kind.Recent) return index
        index += 2 + section.shownRows(layout.isExpanded(section.kind)).size
    }
    return -1
}

/** Stacks items from the top and, while they fit on screen, pushes the items from [tailStart] down to the bottom. */
private class PinTailToBottom(
    private val tailStart: Int,
    private val atTop: () -> Boolean,
) : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        var y = 0
        sizes.forEachIndexed { i, size ->
            outPositions[i] = y
            y += size
        }
        val slack = totalSize - y
        if (slack <= 0 || tailStart < 0 || !atTop() || tailStart !in sizes.indices) return
        for (i in tailStart until sizes.size) outPositions[i] += slack
    }
}

private fun LazyListScope.section(
    section: InboxHomeSection,
    showTopDivider: Boolean,
    expanded: Boolean,
    server: OpenCodeServer,
    showsServers: Boolean,
    minuteNow: Instant,
    secondNow: () -> Instant,
    checkedIDs: Set<String>,
    openingKey: String?,
    ageColumnWidth: Dp,
    spinnerPhase: () -> Float,
    reduceMotion: Boolean,
    highContrast: Boolean,
    checkedTint: Color,
    strings: InboxHomeRowStrings,
    isListMoving: () -> Boolean,
    select: (InboxHomeRow) -> Unit,
    pressed: (InboxHomeRow) -> Unit,
    held: (InboxHomeRow) -> Unit,
    toggle: (InboxHomeSection.Kind) -> Unit,
) {
    val kind = section.kind
    item(key = "inbox-home-header-$kind", contentType = "header") {
        InboxHomeSectionHeader(
            kind = kind,
            count = section.rows.size,
            showTopDivider = showTopDivider,
            expanded = expanded,
            reduceMotion = reduceMotion,
            onToggle = { toggle(kind) },
        )
    }
    items(
        section.shownRows(expanded),
        key = { row ->
            if (row.isDraft) "draft-${row.id}" else "${(row.server ?: server).persistenceID}-${row.id}"
        },
        contentType = { "row" },
    ) { row ->
        val rowServer = row.server ?: server
        val rowKey = "${rowServer.persistenceID}|${row.id}"
        val selecting = checkedIDs.isNotEmpty()
        InboxHomeCard(
            row = row,
            server = rowServer,
            serverName = if (showsServers) rowServer.friendlyName else null,
            minuteNow = minuteNow,
            secondNow = secondNow,
            checked = if (!selecting || row.isDraft) null else rowKey in checkedIDs,
            dimmedForSelection = selecting && row.isDraft,
            opening = openingKey == rowKey,
            ageColumnWidth = ageColumnWidth,
            spinnerPhase = spinnerPhase,
            reduceMotion = reduceMotion,
            highContrast = highContrast,
            checkedTint = checkedTint,
            strings = strings,
            isListMoving = isListMoving,
            select = select,
            pressed = pressed,
            held = held,
        )
    }
    if (kind == InboxHomeSection.Kind.Recent && section.hiddenCount > 0) {
        item(key = "inbox-home-recent-more", contentType = "more") {
            InboxHomeShowMore(expanded) { toggle(kind) }
        }
    }
    item(key = "inbox-home-gap-$kind", contentType = "gap") { Spacer(Modifier.height(InboxHomeMetrics.sectionGap)) }
}

@Composable
private fun InboxHomeSectionHeader(
    kind: InboxHomeSection.Kind,
    count: Int,
    showTopDivider: Boolean,
    expanded: Boolean,
    reduceMotion: Boolean,
    onToggle: () -> Unit,
) {
    val colors = OpenCodeTheme.colors
    val label = stringResource(
        when (kind) {
            InboxHomeSection.Kind.Drafts -> R.string.drawer_inbox_home_drafts
            InboxHomeSection.Kind.NeedsAttention -> R.string.drawer_inbox_home_needs_attention
            InboxHomeSection.Kind.Recent -> R.string.drawer_inbox_home_recent
            InboxHomeSection.Kind.Working -> R.string.drawer_inbox_working
            InboxHomeSection.Kind.Archived -> R.string.drawer_archived
        },
    )
    val style = InboxHomeMetrics.headerStyle
    Column(Modifier.fillMaxWidth()) {
        if (showTopDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InboxHomeMetrics.edge + InboxHomeMetrics.cardPadding)
                    .height(InboxHomeMetrics.sectionDivider)
                    .background(colors.rowDivider),
            )
        }
        if (!kind.isCollapsible) {
            Text(
                label,
                style = style,
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InboxHomeMetrics.edge + InboxHomeMetrics.cardPadding)
                    .padding(top = 12.dp, bottom = 8.dp)
                    .semantics { heading() },
            )
            return@Column
        }
        val turn by animateFloatAsState(
            if (expanded) 0f else 1f,
            MotionRole.MicroIn.animation(if (expanded) MotionPhase.Enter else MotionPhase.Exit, reduceMotion),
            label = "inbox-home-chevron",
        )
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val expandedText = stringResource(R.string.drawer_inbox_home_expanded)
        val collapsedText = stringResource(R.string.drawer_inbox_home_collapsed)
        val isWorkingCollapsed = kind == InboxHomeSection.Kind.Working && !expanded
        val shimmering = isWorkingCollapsed && !reduceMotion && !LocalDrawerHidden.current.value && !rememberTouchExplorationEnabled()
        val shimmer = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(shimmering) {
            if (!shimmering) return@LaunchedEffect
            while (true) {
                withFrameNanos {
                    val t = (AmbientClock.mediaTime() / 2.2) % 1.0
                    shimmer.floatValue = (if (t < 0.0) t + 1.0 else t).toFloat()
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = InboxHomeMetrics.edge)
                .clip(RoundedCornerShape(OpenCodeRadius.sm))
                .clickable(role = Role.Button, onClick = onToggle)
                .heightIn(min = 48.dp)
                .padding(horizontal = InboxHomeMetrics.cardPadding)
                .semantics(mergeDescendants = true) {
                    heading()
                    stateDescription = if (expanded) expandedText else collapsedText
                }
                .testTag("inbox-home-header-$kind"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                label,
                style = style,
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (shimmering) {
                    Modifier.graphicsLayer {
                        val pulse = 0.5f - 0.5f * cos(shimmer.floatValue * 2.0 * PI).toFloat()
                        alpha = 0.55f + 0.45f * pulse
                    }
                } else {
                    Modifier
                },
            )
            OpenCodeIcon(
                SFSymbol.ArrowtriangleDownFill,
                contentDescription = null,
                size = 12.dp,
                tint = colors.secondaryText,
                modifier = Modifier.rotate(turn * if (rtl) 90f else -90f),
            )
            if (kind == InboxHomeSection.Kind.Working && count > 0) {
                Text(
                    "$count",
                    style = InboxHomeMetrics.lineStyle,
                    color = colors.tertiaryText,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun InboxHomeShowMore(expanded: Boolean, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = InboxHomeMetrics.edge)
            .clip(RoundedCornerShape(OpenCodeRadius.sm))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = InboxHomeMetrics.cardPadding)
            .testTag("inbox-home-show-more"),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            stringResource(if (expanded) R.string.drawer_inbox_home_show_less else R.string.drawer_inbox_home_show_more),
            style = InboxHomeMetrics.lineStyle,
            color = colors.secondaryText,
        )
    }
}

@Composable
private fun InboxHomeCatchUpRow(count: Int, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val countText = pluralStringResource(R.plurals.drawer_catch_up_session_count, count, count)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = InboxHomeMetrics.edge)
            .clip(RoundedCornerShape(OpenCodeRadius.sm))
            .clickable(role = Role.Button, onClick = onClick)
            .openCodeTapTarget()
            .semantics { stateDescription = countText }
            .testTag("inbox-home-catch-up")
            .padding(horizontal = InboxHomeMetrics.cardPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InboxHomeMetrics.lineGap),
    ) {
        OpenCodeIcon(SFSymbol.RectangleStack, contentDescription = null, size = InboxHomeMetrics.avatar, tint = colors.signal)
        Text(stringResource(R.string.drawer_catch_up_title), style = InboxHomeMetrics.titleStyle, color = colors.text, modifier = Modifier.weight(1f))
        Text("$count", style = InboxHomeMetrics.ageStyle, color = colors.tertiaryText)
    }
}

/**
 * One card: the project avatar, title and pin; under it the project, then the status (a dot, or
 * the ring while it works) and the age. A tap opens it; a hold chooses it.
 */
@Composable
private fun InboxHomeCard(
    row: InboxHomeRow,
    server: OpenCodeServer,
    serverName: String?,
    minuteNow: Instant,
    secondNow: () -> Instant,
    checked: Boolean?,
    dimmedForSelection: Boolean,
    opening: Boolean,
    ageColumnWidth: Dp,
    spinnerPhase: () -> Float,
    reduceMotion: Boolean,
    highContrast: Boolean,
    checkedTint: Color,
    strings: InboxHomeRowStrings,
    isListMoving: () -> Boolean,
    select: (InboxHomeRow) -> Unit,
    pressed: (InboxHomeRow) -> Unit,
    held: (InboxHomeRow) -> Unit,
) {
    val colors = OpenCodeTheme.colors
    val hold = remember(row.id) { DrawerRowHoldState() }
    val interactionSource = remember(row.id) { MutableInteractionSource() }
    val currentRow by rememberUpdatedState(row)
    val currentSelect by rememberUpdatedState(select)
    val currentPressed by rememberUpdatedState(pressed)
    val currentHeld by rememberUpdatedState(held)
    val currentListMoving by rememberUpdatedState(isListMoving)
    val checkedTintAlpha = if (checked == null) zeroAlpha else rememberCheckedTintAlpha(checked == true)
    val statusText = when (row.status) {
        InboxHomeRow.Status.Attention -> strings.needsInput
        InboxHomeRow.Status.Working -> strings.working
        InboxHomeRow.Status.Failed -> strings.failed
        InboxHomeRow.Status.Unread -> strings.unread
        InboxHomeRow.Status.Read -> null
    }
    val staticAge = if (row.isDraft || row.status == InboxHomeRow.Status.Working) null else age(row, minuteNow)
    val place = remember(row.projectName, serverName) {
        when {
            row.projectName.isEmpty() -> serverName.orEmpty()
            serverName == null -> row.projectName
            else -> "${row.projectName} · $serverName"
        }
    }
    val description = remember(place, row.pinned, strings.pinned, statusText, staticAge) {
        buildString {
            if (place.isNotEmpty()) append(place)
            if (row.pinned) {
                if (isNotEmpty()) append(", ")
                append(strings.pinned)
            }
            if (statusText != null) {
                if (isNotEmpty()) append(", ")
                append(statusText)
            }
            if (staticAge != null) {
                if (isNotEmpty()) append(", ")
                append(staticAge)
            }
        }
    }
    // Archived rows rest faded, as on desktop, unless they wait on the reader.
    val faded = dimmedForSelection || (row.archived && row.status != InboxHomeRow.Status.Attention && checked != true)
    val interaction = remember(row.id, row.isDraft) {
        DrawerRowInteraction(
            sessionID = row.id,
            reorderable = false,
            holdable = !row.isDraft,
            select = { currentSelect(currentRow) },
            pressed = { currentPressed(currentRow) },
            held = { currentHeld(currentRow) },
            isListMoving = { currentListMoving() },
        )
    }
    val activeFill = colors.text.copy(alpha = if (colors.isDark) 0.10f else 0.07f)
    val borderColor = colors.border
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = InboxHomeMetrics.edge)
            .clip(InboxHomeMetrics.cardShape)
            .drawBehind {
                val alpha = checkedTintAlpha()
                if (alpha > 0f) {
                    drawRect(checkedTint.copy(alpha = checkedTint.alpha * alpha))
                } else if (opening) {
                    drawRect(activeFill)
                    if (highContrast) {
                        val inset = 0.5.dp.toPx()
                        val r = (OpenCodeRadius.sm.toPx() - inset).coerceAtLeast(0f)
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - inset * 2, size.height - inset * 2),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(1.dp.toPx()),
                        )
                    }
                }
            }
            .indication(interactionSource, ripple())
            .drawerRowInteraction(
                interaction = interaction,
                hold = hold,
                list = nullLayoutCoordinates,
                row = nullLayoutCoordinates,
                interactionSource = interactionSource,
            )
            .semantics(mergeDescendants = true) {
                testTag = "inbox-home-row-${row.id}"
                role = Role.Button
                contentDescription = row.title
                val chosen = when (checked) {
                    true -> strings.selected
                    false -> strings.notSelected
                    null -> null
                }
                stateDescription = listOfNotNull(chosen, description.ifEmpty { null }).joinToString(", ")
                onClick { currentSelect(currentRow); true }
                if (checked == null && !row.isDraft) onLongClick(strings.selectLabel) { currentHeld(currentRow); true }
            }
            .padding(InboxHomeMetrics.cardPadding),
    ) {
        Column(
            Modifier.clearAndSetSemantics {}.then(if (faded) Modifier.graphicsLayer { alpha = 0.5f } else Modifier),
            verticalArrangement = Arrangement.spacedBy(InboxHomeMetrics.lineSpacing),
        ) {
            Row(Modifier.heightIn(min = InboxHomeMetrics.lineHeight), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InboxHomeMetrics.lineGap)) {
                if (checked == null) {
                    InboxHomeAvatar(row.project, server, highContrast, reduceMotion)
                } else {
                    SelectionLead(
                        checked = checked,
                        restWidth = InboxHomeMetrics.avatar,
                        selectWidth = InboxHomeMetrics.avatar,
                        checkSize = InboxHomeMetrics.avatar,
                    ) {
                        InboxHomeAvatar(row.project, server, highContrast, reduceMotion)
                    }
                }
                Text(
                    row.title,
                    style = InboxHomeMetrics.titleStyle,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (row.pinned) OpenCodeIcon(SFSymbol.Pin, contentDescription = null, size = 16.dp, tint = colors.tertiaryText)
            }
            Row(
                Modifier.heightIn(min = InboxHomeMetrics.lineHeight).padding(start = InboxHomeMetrics.avatar + InboxHomeMetrics.lineGap),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(InboxHomeMetrics.lineGap),
            ) {
                Row(
                    Modifier.weight(1f).alignBy(FirstBaseline),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (row.projectName.isNotEmpty()) {
                        Text(
                            row.projectName,
                            style = InboxHomeMetrics.lineStyle,
                            color = colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
                        )
                    }
                    if (serverName != null) {
                        Text(
                            if (row.projectName.isNotEmpty()) " · $serverName" else serverName,
                            style = InboxHomeMetrics.lineStyle,
                            color = colors.secondaryText,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                }
                if (!row.isDraft) {
                    InboxHomeTrailingMeta(
                        status = if (opening) InboxHomeRow.Status.Working else row.status,
                        row = row,
                        staticAge = staticAge,
                        secondNow = secondNow,
                        ageColumnWidth = ageColumnWidth,
                        spinnerPhase = spinnerPhase,
                        highContrast = highContrast,
                        modifier = Modifier.alignBy(FirstBaseline),
                    )
                }
            }
        }
    }
}

/**
 * Fixed-axis trailing column: a 14 dp status slot aligned to the optical cap-height centre of the
 * age digits, a 6 dp gap, and a right-aligned age column of uniform width so status indicators stay
 * on one vertical axis across every row. Exposes the age text's [FirstBaseline] so the project name
 * and age share one typographic baseline.
 */
@Composable
private fun InboxHomeTrailingMeta(
    status: InboxHomeRow.Status,
    row: InboxHomeRow,
    staticAge: String?,
    secondNow: () -> Instant,
    ageColumnWidth: Dp,
    spinnerPhase: () -> Float,
    highContrast: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = OpenCodeTheme.colors
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.size(InboxHomeMetrics.statusSlot), contentAlignment = Alignment.Center) {
                InboxHomeStatus(status, spinnerPhase, highContrast)
            }
            if (row.status == InboxHomeRow.Status.Working) {
                InboxHomeWorkingAge(row, secondNow)
            } else {
                Text(
                    staticAge.orEmpty(),
                    style = InboxHomeMetrics.ageStyle,
                    color = colors.tertiaryText,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        },
    ) { measurables, constraints ->
        val slotPx = InboxHomeMetrics.statusSlot.roundToPx()
        val gapPx = InboxHomeMetrics.statusAgeGap.roundToPx()
        val minAgePx = ageColumnWidth.roundToPx()
        val statusPlaceable = measurables[0].measure(Constraints.fixed(slotPx, slotPx))
        val agePlaceable = measurables[1].measure(
            constraints.copy(minWidth = minAgePx, minHeight = 0),
        )
        val width = statusPlaceable.width + gapPx + agePlaceable.width
        val height = maxOf(statusPlaceable.height, agePlaceable.height)
        val ageY = ((height - agePlaceable.height) / 2f).roundToInt()
        val baseline = agePlaceable[FirstBaseline]
        val capHeightPx = InboxHomeMetrics.ageStyle.fontSize.toPx() * 0.73f
        val statusY = if (baseline != AlignmentLine.Unspecified) {
            (ageY + baseline - capHeightPx / 2f - statusPlaceable.height / 2f).roundToInt()
        } else {
            ((height - statusPlaceable.height) / 2f).roundToInt()
        }
        val alignmentLines: Map<AlignmentLine, Int> = if (baseline != AlignmentLine.Unspecified) {
            mapOf(FirstBaseline to ageY + baseline)
        } else {
            emptyMap()
        }
        layout(width, height, alignmentLines) {
            statusPlaceable.placeRelative(0, statusY)
            agePlaceable.placeRelative(statusPlaceable.width + gapPx, ageY)
        }
    }
}

@Composable
private fun InboxHomeWorkingAge(row: InboxHomeRow, secondNow: () -> Instant) {
    val colors = OpenCodeTheme.colors
    Text(
        age(row, secondNow()),
        style = InboxHomeMetrics.ageStyle,
        color = colors.tertiaryText,
        textAlign = TextAlign.End,
        maxLines = 1,
        softWrap = false,
    )
}

private val nullLayoutCoordinates: () -> LayoutCoordinates? = { null }
private val zeroAlpha: () -> Float = { 0f }

@Composable
private fun InboxHomeStatus(
    status: InboxHomeRow.Status,
    spinnerPhase: () -> Float,
    highContrast: Boolean,
) {
    val colors = OpenCodeTheme.colors
    when (status) {
        InboxHomeRow.Status.Working -> InboxHomeDotSpinner(
            phase = spinnerPhase,
            highContrast = highContrast,
            modifier = Modifier.size(InboxHomeMetrics.statusSlot),
        )
        InboxHomeRow.Status.Attention -> Box(Modifier.size(7.dp).background(colors.warning, CircleShape))
        InboxHomeRow.Status.Failed -> Box(Modifier.size(7.dp).background(colors.danger, CircleShape))
        InboxHomeRow.Status.Unread -> Box(Modifier.size(7.dp).background(colors.signal, CircleShape))
        InboxHomeRow.Status.Read -> Unit
    }
}

/**
 * OpenCode (Rune)'s 5 × 5 rounded-dot activity matrix inside a 14 dp slot: integer pixel-snapped
 * dots and gaps (no subpixel blur or alternating column widths), tinted to [OpenCodeColors.tertiaryText]
 * to match the age label, with a 1.8 s clockwise radar sweep and a steady centre dot.
 */
@Composable
private fun InboxHomeDotSpinner(
    phase: () -> Float,
    highContrast: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = OpenCodeTheme.colors.tertiaryText
    Spacer(
        modifier
            .clearAndSetSemantics {}
            .drawWithCache {
                val slotPx = size.width.roundToInt().coerceAtLeast(9)
                val targetGridPx = (12.5.dp.toPx()).roundToInt().coerceAtMost(slotPx)
                val gapPx = (targetGridPx / 16f).roundToInt().coerceAtLeast(1)
                val dotPx = ((targetGridPx - 4 * gapPx) / 5).coerceAtLeast(1)
                val stepPx = dotPx + gapPx
                val gridPx = 5 * dotPx + 4 * gapPx
                val originX = floor((size.width - gridPx) / 2f)
                val originY = floor((size.height - gridPx) / 2f)
                val dotSize = Size(dotPx.toFloat(), dotPx.toFloat())
                val radiusPx = (dotPx * 0.24f).roundToInt().coerceAtLeast(1).toFloat()
                val dotRadius = CornerRadius(radiusPx, radiusPx)
                val baseAlpha = if (highContrast) 0.32f else 0.20f
                val centerAlpha = if (highContrast) 0.78f else 0.64f
                val twoPi = (2.0 * PI).toFloat()
                val tailSpan = (0.75 * PI).toFloat()
                val xs = FloatArray(5) { col -> originX + col * stepPx }
                val ys = FloatArray(5) { row -> originY + row * stepPx }
                val angles = FloatArray(25) { index ->
                    val r = index / 5
                    val c = index % 5
                    if (r == 2 && c == 2) -1f else {
                        var a = atan2((c - 2).toDouble(), (2 - r).toDouble()).toFloat()
                        if (a < 0f) a += twoPi
                        a
                    }
                }
                onDrawBehind {
                    val phi = phase() * twoPi
                    for (index in 0 until 25) {
                        val row = index / 5
                        val col = index % 5
                        val theta = angles[index]
                        val alpha = if (theta < 0f) {
                            centerAlpha
                        } else {
                            var delta = (phi - theta) % twoPi
                            if (delta < 0f) delta += twoPi
                            val falloff = (1f - delta / tailSpan).coerceAtLeast(0f)
                            baseAlpha + (1f - baseAlpha) * falloff * falloff
                        }
                        drawRoundRect(
                            color = color.copy(alpha = color.alpha * alpha),
                            topLeft = Offset(xs[col], ys[row]),
                            size = dotSize,
                            cornerRadius = dotRadius,
                        )
                    }
                }
            },
    )
}

@Composable
private fun InboxHomeAvatar(project: OpenCodeProject, server: OpenCodeServer, highContrast: Boolean, reduceMotion: Boolean) {
    DrawerListProjectTile(
        project = project,
        server = server,
        muted = false,
        side = InboxHomeMetrics.avatar,
        increasedContrast = highContrast,
        reducedMotion = reduceMotion,
    )
}

/** Desktop's age: seconds while it works, else now / m / h / d. */
private fun age(row: InboxHomeRow, now: Instant): String {
    val seconds = java.time.Duration.between(row.since, now).seconds.coerceAtLeast(0L)
    if (row.status == InboxHomeRow.Status.Working && seconds < 60) return "${seconds}s"
    return InboxSidebarRow.age(row.since, now)
}

/** The Inbox Home switch as Home reads it (off by default). */
@Composable
internal fun rememberInboxHomeOn(): Boolean {
    val feature = ExperimentalFeature.inboxHome
    val stored by remember(feature) { shared(feature.key).flow }.collectAsState()
    return feature.isActive(stored)
}

internal object InboxHomeMetrics {
    val edge = 8.dp
    val cardPadding = 12.dp
    val avatar = 20.dp
    val lineHeight = 20.dp
    val lineSpacing = 6.dp
    val lineGap = 10.dp
    val sectionGap = 10.dp
    val statusSlot = 14.dp
    val statusAgeGap = 6.dp
    val minAgeWidth = 26.dp
    val sectionDivider = 0.5.dp
    val cardShape = RoundedCornerShape(OpenCodeRadius.sm)

    private val noFontPadding = PlatformTextStyle(includeFontPadding = false)
    val titleStyle: TextStyle = OpenCodeTextStyles.callout.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.04).sp)
    val lineStyle: TextStyle = OpenCodeTextStyles.subheadline.copy(letterSpacing = (-0.04).sp, platformStyle = noFontPadding)
    val headerStyle: TextStyle = lineStyle.copy(fontWeight = FontWeight.Medium)
    val ageStyle: TextStyle = OpenCodeTextStyles.caption1.copy(fontFeatureSettings = "tnum", platformStyle = noFontPadding)
}
