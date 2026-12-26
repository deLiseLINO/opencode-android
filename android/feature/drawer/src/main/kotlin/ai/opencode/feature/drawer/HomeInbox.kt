package ai.opencode.feature.drawer

import ai.opencode.core.R as CoreR
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.motion.rememberFrameDurationSeconds
import ai.opencode.core.sharing.shared
import ai.opencode.server.ServerSharedKeys
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodeNotice
import ai.opencode.core.ui.OpenCodeNoticePresence
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.container.clearAndMergeSemantics
import ai.opencode.feature.drawer.container.containerPoseLayer
import ai.opencode.feature.drawer.list.DeleteInboxSelectionConfirmation
import ai.opencode.feature.drawer.list.DrawerSelectionBar
import ai.opencode.feature.drawer.list.InboxHomeList
import ai.opencode.feature.drawer.list.InboxHomeMetrics
import ai.opencode.feature.drawer.list.LocalDrawerHidden
import ai.opencode.feature.drawer.list.LocalDrawerSelection
import ai.opencode.feature.drawer.list.SelectionHeaderSwap
import ai.opencode.feature.drawer.list.inboxSelectionActions
import ai.opencode.feature.drawer.motion.DrawerMotionState
import ai.opencode.feature.drawer.motion.DrawerMotionTunables
import ai.opencode.feature.drawer.motion.DrawerPanEvent
import ai.opencode.feature.drawer.motion.DrawerSearchPill
import ai.opencode.feature.drawer.motion.drawerDirectionalPan
import ai.opencode.feature.drawer.motion.drawerPanDrawer
import ai.opencode.feature.drawer.motion.rememberDrawerMotionState
import ai.opencode.feature.drawer.style.drawerCanvas
import ai.opencode.feature.media.TranscriptMetrics
import ai.opencode.feature.session.SessionFeature
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.time.Instant

/**
 * Inbox Home (experimental): the inbox fills the screen and a tapped session opens over it, its
 * header's Back (or system back at its root) returning here. There's no drawer. While the inbox
 * shows, `showsInbox` marks the session's transcript covered and pauses polling, keeping the
 * session composed beneath the inbox once warmed so reopening skips rebuilding `SessionView`.
 */
@Composable
internal fun HomeInbox(
    store: StoreOf<HomeFeature.State, HomeFeature.Action>,
    view: HomeViewState,
    usesSidebar: Boolean,
    drawerWidth: Dp,
    reducedMotion: Boolean,
    hasDetail: Boolean,
) {
    val showsInbox by store.observe { it.showsInbox }
    // There's no drawer to open: a request to open it (a computer just paired) shows the inbox instead.
    SideEffect { if (view.isSessionDrawerPresented) view.isSessionDrawerPresented = false }
    val colors = OpenCodeTheme.colors
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val showInbox = showsInbox || !hasDetail
    // Keep the session mounted once opened (or after a short warm-up delay) so both tapping a row
    // and swiping left from Inbox reveal the session immediately without rebuilding SessionView.
    val hasMountedSessionState = remember(store) { mutableStateOf(!showInbox) }
    if (!showInbox) hasMountedSessionState.value = true
    LaunchedEffect(store, hasDetail) {
        if (!hasDetail || hasMountedSessionState.value) return@LaunchedEffect
        delay(600)
        hasMountedSessionState.value = true
    }
    val hasMountedSession = hasMountedSessionState.value

    val haptics = remember { dependency(HapticsClient) }
    val motion = rememberDrawerMotionState(initiallyPresented = showInbox)
    val frameDuration = rememberFrameDurationSeconds()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val atRoot by store.observe {
        it.catchUp == null && it.subagentStack.isEmpty() && it.sessionDetail?.browser?.pageID == null &&
            it.settings == null && it.topDetail?.activePicker == null && it.topDetail?.shellOutput == null
    }
    val pushed by store.observe { it.subagentStack.isNotEmpty() || it.sessionDetail?.browser?.pageID != null }
    val modalBlocking by store.observe {
        it.catchUp != null || it.settings != null || it.topDetail?.activePicker != null || it.topDetail?.shellOutput != null
    }
    // Opening inbox via header Back button drives motion first (which plays Haptic.snap via
    // onCommitted); `onArrived(true)` commits `BackToInboxTapped` once the spring lands.
    val openInboxByButton = remember(motion) {
        { motion.setPresented(true, animated = true) }
    }

    // Keep `HomeInbox` itself from reading `motion.isCardMoving` / `motion.progress` directly
    // in composition — only read discrete states inside `HomeInboxScreen` / effects, matching
    // `SessionDrawerContainer` (which never recomposes `cardContent` or `drawer` when a drag starts!).
    val sessionFullyCovered = remember(motion, hasDetail) {
        derivedStateOf {
            !hasDetail || (motion.isPresented && !motion.isCardMoving && (motion.width <= 0f || motion.progress >= 1f))
        }
    }
    val inboxFullyHidden = remember(motion, hasDetail) {
        derivedStateOf {
            hasDetail && !motion.isPresented && !motion.isCardMoving && motion.progress <= 0f
        }
    }
    val inboxSettledOpen = remember(motion, hasDetail) {
        derivedStateOf {
            !hasDetail || (motion.isPresented && !motion.isCardMoving && (motion.width <= 0f || motion.progress >= 1f))
        }
    }
    val sessionInteractive = remember(motion, hasDetail) {
        derivedStateOf {
            hasDetail && !motion.isPresented && !motion.isCardMoving && motion.progress <= 0f
        }
    }
    val inboxInteractive = remember(motion, hasDetail) {
        derivedStateOf {
            !hasDetail || (motion.isPresented && !motion.isCardMoving && (motion.width <= 0f || motion.progress >= 1f))
        }
    }
    val inboxDraws = remember(motion, hasDetail) {
        derivedStateOf {
            !hasDetail || motion.isPresented || motion.isCardMoving || motion.progress > 0f
        }
    }
    // `LocalDrawerHidden` receives `inboxHidden` (a State<Boolean>) directly without reading it here.
    val inboxHidden = remember(inboxSettledOpen) { derivedStateOf { !inboxSettledOpen.value } }

    // Cancel an in-flight drag quietly if a modal surface, search, selection or pushed screen appears.
    val swipeAllowed = hasDetail && hasMountedSession && !modalBlocking && !pushed
    val currentSwipeAllowed = rememberUpdatedState(swipeAllowed)
    val currentCanSwipe: () -> Boolean = remember(view, motion) {
        {
            currentSwipeAllowed.value &&
                (!motion.isPresented || (!view.search.isSearching && !view.selection.isActive))
        }
    }
    LaunchedEffect(modalBlocking, pushed, view.search.isSearching, view.selection.isActive, hasDetail) {
        if (!currentCanSwipe() && motion.isCardMoving && motion.progress > 0f && motion.progress < 1f) {
            motion.cancelDrag()
        }
    }

    // Clear focus/keyboard once the inbox finishes covering the session (off the swipe path),
    // and clear selection when the inbox is hidden.
    LaunchedEffect(sessionFullyCovered) {
        androidx.compose.runtime.snapshotFlow { sessionFullyCovered.value }
            .collect { covered ->
                if (covered) {
                    focusManager.clearFocus(force = true)
                    keyboard?.hide()
                }
            }
    }
    LaunchedEffect(inboxFullyHidden) {
        androidx.compose.runtime.snapshotFlow { inboxFullyHidden.value }
            .collect { hidden ->
                if (hidden && view.selection.isActive) view.selection.clear()
            }
    }

    // Track the last reducer `showInbox` we saw, so a swipe-in-flight isn't fought by stale
    // reducer state, while external transitions (row tap, New Session, Catch Up exit) drive motion.
    val lastSyncedShowInbox = remember(store) { mutableStateOf(showInbox) }
    LaunchedEffect(showInbox) {
        val changed = showInbox != lastSyncedShowInbox.value
        lastSyncedShowInbox.value = showInbox
        if (changed && motion.isPresented != showInbox) {
            motion.setPresented(showInbox, animated = true)
        }
    }

    SideEffect {
        motion.reducedMotion = reducedMotion
        motion.frameDurationSeconds = frameDuration
        motion.recedes = false
        motion.callbacks = DrawerMotionState.Callbacks(
            onTouchDown = { haptics.prepare(Haptic.snap) },
            onCommitted = { haptics.play(Haptic.snap) },
            // Send reducer state only once the spring visually lands on the edge (matching
            // SessionDrawerContainer's `onArrived`), so mid-swipe frames never run HomeFeature
            // reducer updates / markingTopScreen / syncingTranscriptCover / syncingPollingPause!
            onArrived = { open ->
                if (open && !store.state.showsInbox) {
                    store.send(HomeFeature.Action.BackToInboxTapped)
                } else if (!open && store.state.showsInbox && store.state.sessionDetail != null) {
                    store.send(HomeFeature.Action.InboxSwipedClosed)
                }
            },
            onSuspendContent = {
                focusManager.clearFocus(force = true)
                keyboard?.hide()
            },
        )
    }

    // Pass a stable `OnBackPressedDispatcherOwner` to `HomeLayout` (never swap CompositionLocal
    // providers around `HomeLayout`, because swapping `LocalOnBackPressedDispatcherOwner` or
    // `LocalScreenCovered` recomposes the entire `SessionView` tree for ~80 ms on swipe start!).
    // Instead, when the session is covered we pause it via `VisibilityChanged(false)` + `showsInbox`,
    // and hide it from layout/a11y/touches via modifiers.
    val sessionTouchShield = remember(sessionInteractive) {
        Modifier.pointerInput(sessionInteractive) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (!sessionInteractive.value) {
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }
    }
    val inboxTouchShield = remember(inboxInteractive) {
        Modifier.pointerInput(inboxInteractive) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (!inboxInteractive.value) {
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }
    }
    val scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = INBOX_SCRIM_ALPHA)
    val shadowBaseColor = Color.Black
    val containerPoseBlock: GraphicsLayer.(Size, Float) -> Unit = remember(motion, hasDetail, rtl) {
        { size, densityPx ->
            val p = if (hasDetail) motion.progress else 1f
            alpha = if (p <= 0f) 0f else 1f
            translationX = (p - 1f) * size.width * if (rtl) -1f else 1f
            // Round trailing corners while sliding (0 < p < 1); no outline at rest (p == 0 or 1).
            // Hardware-accelerated RoundRect outline extended past the leading edge by `radiusPx`
            // rounds only the trailing corners without a software Path clip.
            if (p > 0.001f && p < 0.999f) {
                val edge = minOf(1f, p / INBOX_EDGE_RAMP, (1f - p) / INBOX_EDGE_RAMP)
                val radiusPx = INBOX_TRAILING_CORNER.value * edge * densityPx
                if (radiusPx > 0.5f) {
                    val left = if (rtl) 0f else -radiusPx
                    val rectWidth = size.width + radiusPx
                    setRoundRectOutline(Offset(left, 0f), Size(rectWidth, size.height), radiusPx)
                    clip = true
                } else {
                    clip = false
                }
            } else {
                clip = false
            }
        }
    }
    val inboxBoxModifier = remember(view.panRegions, containerPoseBlock, inboxDraws) {
        Modifier
            .fillMaxSize()
            .zIndex(2f)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                if (!inboxDraws.value) {
                    layout(0, 0) {}
                } else {
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.placeRelative(0, 0) }
                }
            }
            .drawerPanDrawer(view.panRegions)
            .containerPoseLayer(containerPoseBlock)
    }
    val sessionBoxModifier = remember(colors.drawerCanvas) {
        Modifier
            .fillMaxSize()
            .zIndex(0f)
            .background(colors.drawerCanvas)
    }

    // Wrap the session and inbox in `movableContentOf` / stable composables so `HomeInbox`
    // recomposing on discrete resting transitions never re-enters `HomeLayout` or `InboxHomeScreen`.
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .drawerDirectionalPan(
                regions = view.panRegions,
                isDrawerPresented = { motion.isPresented },
                isContentPushed = { pushed },
                enabled = { currentCanSwipe() },
                allowTimeReveal = false,
                onTouchDown = motion::touchDown,
            ) { event ->
                when (event) {
                    is DrawerPanEvent.Began -> {
                        if (!event.isRevealingTimes) {
                            motion.beginDrag()
                            motion.drag(event.fingerTranslation)
                        }
                    }
                    is DrawerPanEvent.Changed -> {
                        if (!event.isRevealingTimes) motion.drag(event.fingerTranslation)
                    }
                    is DrawerPanEvent.Ended -> {
                        if (!event.isRevealingTimes) motion.endDrag(event.velocity)
                    }
                    is DrawerPanEvent.Cancelled -> {
                        if (!event.isRevealingTimes) motion.cancelDrag()
                    }
                }
            },
    ) {
        // Always-mounted container width sync: run inside SideEffect so `motion.updateWidth`
        // never mutates snapshot state mid-composition, and avoid locking `inboxInteractive`
        // while `motion.width == 0f` before the first measure.
        val fullWidth = maxWidth
        SideEffect {
            if (motion.width != fullWidth.value) {
                motion.updateWidth(fullWidth.value)
            }
        }

        // Layer 1: Session (stays still underneath — never unplaced or recomposed on swipe,
        // matching SessionDrawerContainer's card layer so swiping the inbox in/out never triggers
        // a 70 ms LazyColumn re-measure of the transcript!).
        if (hasDetail && hasMountedSession) {
            HomeInboxSessionHost(
                store = store,
                view = view,
                usesSidebar = usesSidebar,
                drawerWidth = drawerWidth,
                reducedMotion = reducedMotion,
                atRoot = atRoot,
                motion = motion,
                sessionBoxModifier = sessionBoxModifier,
                sessionFullyCovered = sessionFullyCovered,
                sessionInteractive = sessionInteractive,
                sessionTouchShield = sessionTouchShield,
                openInboxByButton = openInboxByButton,
            )
        }

        // Layer 2: Scrim darkening the stationary session + soft trailing edge shadow next to the
        // sliding inbox (always mounted so drag start never triggers a composition pass).
        if (hasDetail && hasMountedSession) {
            Box(
                Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .drawBehind {
                        val p = motion.progress
                        if (p > 0f && p < 1f) {
                            drawRect(scrimColor, alpha = scrimColor.alpha * p)
                            val edge = minOf(1f, p / INBOX_EDGE_RAMP, (1f - p) / INBOX_EDGE_RAMP).coerceAtLeast(0f)
                            val shadowWidth = (INBOX_EDGE_SHADOW * edge).toPx()
                            if (shadowWidth > 0.5f) {
                                val shadowColors = listOf(
                                    shadowBaseColor.copy(alpha = 0.24f * edge),
                                    Color.Transparent,
                                )
                                if (rtl) {
                                    val edgeX = size.width * (1f - p)
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = shadowColors.reversed(),
                                            startX = edgeX - shadowWidth,
                                            endX = edgeX,
                                        ),
                                        topLeft = Offset(edgeX - shadowWidth, 0f),
                                        size = Size(shadowWidth, size.height),
                                    )
                                } else {
                                    val edgeX = size.width * p
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = shadowColors,
                                            startX = edgeX,
                                            endX = edgeX + shadowWidth,
                                        ),
                                        topLeft = Offset(edgeX, 0f),
                                        size = Size(shadowWidth, size.height),
                                    )
                                }
                            }
                        }
                    },
            )
        }

        // Layer 3: Full-screen Inbox sliding in from the leading edge via `containerPoseLayer`
        // (pure DrawModifierNode, zero semantics/onGloballyPositioned invalidations per frame,
        // matching SessionDrawerContainer). Isolated into its own composable so resting-state flips
        // don't recompose `HomeInbox` or `HomeLayout`.
        HomeInboxPanelHost(
            store = store,
            view = view,
            reducedMotion = reducedMotion,
            inboxBoxModifier = inboxBoxModifier,
            inboxHidden = inboxHidden,
            inboxFullyHidden = inboxFullyHidden,
            inboxSettledOpen = inboxSettledOpen,
            inboxInteractive = inboxInteractive,
            inboxTouchShield = inboxTouchShield,
        )
    }
}

@Composable
private fun HomeInboxSessionHost(
    store: StoreOf<HomeFeature.State, HomeFeature.Action>,
    view: HomeViewState,
    usesSidebar: Boolean,
    drawerWidth: Dp,
    reducedMotion: Boolean,
    atRoot: Boolean,
    motion: DrawerMotionState,
    sessionBoxModifier: Modifier,
    sessionFullyCovered: androidx.compose.runtime.State<Boolean>,
    sessionInteractive: androidx.compose.runtime.State<Boolean>,
    sessionTouchShield: Modifier,
    openInboxByButton: () -> Unit,
) {
    // Predictive Back on the root session pulls the full-screen inbox 25% into view and
    // commits with Haptic.snap on release, matching SessionDrawerContainer.
    PredictiveBackHandler(enabled = !motion.isPresented && atRoot) { progress ->
        var began = false
        try {
            progress.collect { event ->
                if (!began) {
                    motion.touchDown()
                    motion.beginDrag()
                    began = true
                }
                motion.drag(event.progress * motion.width * DrawerMotionTunables.BACK_PREVIEW_TRAVEL)
            }
            if (began) {
                motion.endBackOpen()
            } else {
                openInboxByButton()
            }
        } catch (cancelled: CancellationException) {
            if (began) motion.cancelDrag()
            throw cancelled
        }
    }
    // Keep `HomeLayout` in a single `movableContentOf` so `HomeInboxSessionHost` toggling
    // accessibility/focus modifiers or touch shield never re-enters `HomeLayout`'s composition!
    val currentUsesSidebar = rememberUpdatedState(usesSidebar)
    val currentDrawerWidth = rememberUpdatedState(drawerWidth)
    val currentReducedMotion = rememberUpdatedState(reducedMotion)
    val currentOpenInbox = rememberUpdatedState(openInboxByButton)
    val sessionContent = remember(store, view) {
        androidx.compose.runtime.movableContentOf {
            HomeLayout(
                store = store,
                view = view,
                usesSidebar = currentUsesSidebar.value,
                drawerWidth = currentDrawerWidth.value,
                reducedMotion = currentReducedMotion.value,
                onInboxBack = { currentOpenInbox.value() },
            )
        }
    }
    Box(sessionBoxModifier) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (sessionFullyCovered.value) Modifier.focusProperties { canFocus = false }.clearAndMergeSemantics() else Modifier),
        ) {
            sessionContent()
        }
        if (!sessionInteractive.value) {
            Box(Modifier.fillMaxSize().then(sessionTouchShield))
        }
    }
}

@Composable
private fun HomeInboxPanelHost(
    store: StoreOf<HomeFeature.State, HomeFeature.Action>,
    view: HomeViewState,
    reducedMotion: Boolean,
    inboxBoxModifier: Modifier,
    inboxHidden: androidx.compose.runtime.State<Boolean>,
    inboxFullyHidden: androidx.compose.runtime.State<Boolean>,
    inboxSettledOpen: androidx.compose.runtime.State<Boolean>,
    inboxInteractive: androidx.compose.runtime.State<Boolean>,
    inboxTouchShield: Modifier,
) {
    val currentReducedMotion = rememberUpdatedState(reducedMotion)
    // Do NOT pass `inboxSettledOpen.value` as a boolean parameter into `InboxHomeScreen`: passing
    // a State<Boolean> keeps `InboxHomeScreen` from recomposing its entire header + LazyColumn
    // whenever a swipe begins or settles!
    val inboxContent = remember(store, view, inboxSettledOpen) {
        androidx.compose.runtime.movableContentOf {
            InboxHomeScreen(
                store = store,
                view = view,
                reducedMotion = currentReducedMotion.value,
                visibleState = inboxSettledOpen,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
    CompositionLocalProvider(LocalDrawerHidden provides inboxHidden) {
        Box(
            inboxBoxModifier.then(
                if (inboxFullyHidden.value) Modifier.focusProperties { canFocus = false }.clearAndMergeSemantics() else Modifier,
            ),
        ) {
            inboxContent()
            if (!inboxInteractive.value && !inboxFullyHidden.value) {
                Box(Modifier.fillMaxSize().then(inboxTouchShield))
            }
        }
    }
}

private const val INBOX_SCRIM_ALPHA = 0.32f
private const val INBOX_EDGE_RAMP = 0.08f
private val INBOX_TRAILING_CORNER = 16.dp
private val INBOX_EDGE_SHADOW = 8.dp

@Composable
private fun InboxHomeBackHandlers(
    visibleState: androidx.compose.runtime.State<Boolean>,
    view: HomeViewState,
    selection: ai.opencode.feature.drawer.list.DrawerSelection,
) {
    val vis = visibleState.value
    BackHandler(enabled = vis && view.search.isSearching) { view.endSearch() }
    BackHandler(enabled = vis && selection.isActive) { selection.clear() }
}

/** The inbox: the server's name, search and New Session over the sections. */
@Composable
private fun InboxHomeScreen(
    store: StoreOf<HomeFeature.State, HomeFeature.Action>,
    view: HomeViewState,
    reducedMotion: Boolean,
    visibleState: androidx.compose.runtime.State<Boolean>,
    modifier: Modifier = Modifier,
) {
    val colors = OpenCodeTheme.colors
    val selection = view.selection
    val haptics = remember { dependency(HapticsClient) }
    val lastInputs = remember(store) { mutableStateOf(store.state.inboxHomeInputs()) }
    LaunchedEffect(store, visibleState) {
        androidx.compose.runtime.snapshotFlow { visibleState.value }
            .collect { isVis ->
                if (isVis) {
                    val fresh = store.state.inboxHomeInputs()
                    if (fresh != lastInputs.value) lastInputs.value = fresh
                }
            }
    }
    LaunchedEffect(store, visibleState) {
        store.states.collect { state ->
            if (!visibleState.value) return@collect
            val next = state.inboxHomeInputs()
            if (next != lastInputs.value) lastInputs.value = next
        }
    }
    val inputs = lastInputs.value
    val model = remember(inputs) { inputs.toModel() }
    val catchUpCount by store.observe { if (it.catchUp == null) it.catchUpSessions.size else 0 }
    val snapshotLoaded by store.observe { it.snapshotLoaded }
    val server by store.observe { it.server }
    val search by store.observe { it.search }
    val disconnected by store.observe { it.connectionStatus == HomeConnectionFeature.State.ConnectionStatus.disconnected }
    val failure by store.observe { it.deletionError ?: it.inboxSidebarStatus.archiveError }
    val savedServers by remember { shared(ServerSharedKeys.savedServers).flow }.collectAsState()
    val hasOtherServers = savedServers.any { it.persistenceID != server.persistenceID }
    val switchNote by store.observe { s -> s.serverSwitchNote?.takeIf { !it.keepsDraft } }
    val switchingTo by store.observe { it.switchingTo }
    val openingLocalID by store.observe { it.selectedTranscriptFetch?.sessionID }
    var openingTappedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(visibleState, server.persistenceID, switchingTo, switchNote) {
        androidx.compose.runtime.snapshotFlow { visibleState.value }.collect { isVis ->
            if (!isVis || switchingTo == null) openingTappedKey = null
        }
    }
    val openingKey = openingTappedKey ?: openingLocalID?.let { "${server.persistenceID}|$it" }
    val layout by remember { shared(InboxHomeLayout.key).flow }.collectAsState()
    var minuteNow by remember { mutableStateOf(Instant.now()) }
    val secondNowState = remember { mutableStateOf(Instant.now()) }
    val hasVisibleWorking = remember(model, layout) {
        model.sections.any { section ->
            section.shownRows(layout.isExpanded(section.kind)).any { it.status == InboxHomeRow.Status.Working }
        }
    }
    val currentHasVisibleWorking = rememberUpdatedState(hasVisibleWorking)
    LaunchedEffect(visibleState) {
        androidx.compose.runtime.snapshotFlow { visibleState.value }
            .collectLatest { isVis ->
                if (!isVis) return@collectLatest
                minuteNow = Instant.now()
                while (true) {
                    delay(60_000L - System.currentTimeMillis() % 60_000L)
                    minuteNow = Instant.now()
                }
            }
    }
    LaunchedEffect(visibleState) {
        androidx.compose.runtime.snapshotFlow { visibleState.value && currentHasVisibleWorking.value }
            .collectLatest { ticks ->
                if (!ticks) return@collectLatest
                secondNowState.value = Instant.now()
                while (true) {
                    delay(1_000L - System.currentTimeMillis() % 1_000L)
                    secondNowState.value = Instant.now()
                }
            }
    }
    LaunchedEffect(server.persistenceID) {
        store.send(HomeFeature.Action.InboxSidebar(InboxSidebarFeature.Action.ArchivedListRequested))
    }
    // Isolated composable so reading `visibleState.value` for BackHandler never recomposes `InboxHomeScreen`!
    InboxHomeBackHandlers(visibleState, view, selection)
    var shownCount by remember { mutableIntStateOf(0) }
    if (selection.isActive) shownCount = selection.ids.size

    val listState = rememberLazyListState()
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val toggleSection = remember(store) { { kind: InboxHomeSection.Kind -> store.send(HomeFeature.Action.InboxHomeSectionToggled(kind)) } }
    val openCatchUp = remember(store) { { store.send(HomeFeature.Action.catchUpTapped) } }
    val heldRow = remember(store, selection) {
        { row: InboxHomeRow ->
            if (!row.isDraft) {
                val key = "${(row.server ?: store.state.server).persistenceID}|${row.id}"
                selection.toggle(key)
            }
        }
    }
    val openRow = remember(store, view, selection, haptics) {
        { row: InboxHomeRow ->
            val remote = row.server
            if (selection.isActive) {
                if (!row.isDraft) {
                    haptics.play(Haptic.selection)
                    val key = "${(remote ?: store.state.server).persistenceID}|${row.id}"
                    selection.toggle(key)
                }
            } else if (remote != null) {
                openingTappedKey = "${remote.persistenceID}|${row.id}"
                view.selectSessionOnServer(remote, row.id)
            } else {
                openingTappedKey = "${store.state.server.persistenceID}|${row.id}"
                if (row.archived) store.send(HomeFeature.Action.InboxSidebar(InboxSidebarFeature.Action.ArchivedRowTapped(row.id)))
                view.endSearch()
                view.keyboardHold?.cardWillChange()
                store.send(HomeFeature.Action.SessionTapped(row.id))
            }
        }
    }
    val pressedRow = remember(store, selection) {
        { row: InboxHomeRow ->
            if (!selection.isActive && !row.isDraft && !row.isRemote && !row.archived) {
                store.send(HomeFeature.Action.DrawerRowPressed(row.id))
            }
        }
    }
    Box(
        modifier
            .fillMaxSize()
            .background(colors.drawerCanvas)
            .windowInsetsPadding(safe),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = TranscriptMetrics.readableColumnWidth).fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = InboxHomeMetrics.edge, vertical = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                SelectionHeaderSwap(
                    active = selection.isActive,
                    bar = {
                        val (main, overflow) = inboxSelectionActions(store, model, selection)
                        DrawerSelectionBar(count = shownCount, onClose = selection::clear, actions = main, overflow = overflow)
                    },
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            DrawerSearchPill(
                                state = view.search,
                                text = search,
                                onTextChange = { store.send(HomeFeature.Action.SearchChanged(it)) },
                                reducedMotion = reducedMotion,
                                onEnd = view::endSearch,
                                keyboardHold = view.keyboardHold,
                            )
                        }
                        OpenCodeIconButton(
                            SFSymbol.SquareAndPencil,
                            contentDescription = stringResource(R.string.drawer_new_session),
                            onClick = view::startNewSessionFromDrawer,
                            style = OpenCodeIconButtonStyle.Standard,
                            enabled = !disconnected || hasOtherServers,
                            modifier = Modifier.testTag("inbox-home-new-session"),
                        )
                        OpenCodeIconButton(
                            SFSymbol.GearshapeFill,
                            contentDescription = stringResource(CoreR.string.common_settings),
                            onClick = view::openSettings,
                            style = OpenCodeIconButtonStyle.Standard,
                            modifier = Modifier.testTag("inbox-home-settings"),
                        )
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(LocalDrawerSelection provides selection) {
                    InboxHomeList(
                        model = model,
                        layout = layout,
                        server = server,
                        minuteNow = minuteNow,
                        secondNow = { secondNowState.value },
                        catchUpCount = if (search.isEmpty()) catchUpCount else 0,
                        checkedIDs = selection.ids,
                        openingKey = openingKey,
                        pinRecentToBottom = search.isEmpty() && !view.search.isSearching,
                        listState = listState,
                        contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                        select = openRow,
                        pressed = pressedRow,
                        held = heldRow,
                        toggle = toggleSection,
                        openCatchUp = openCatchUp,
                    )
                }
                if (model.isEmpty && (search.isNotEmpty() || catchUpCount == 0) && snapshotLoaded) {
                    Text(
                        stringResource(if (search.isEmpty()) R.string.drawer_inbox_home_empty else R.string.drawer_no_results),
                        style = OpenCodeTextStyles.subheadline,
                        color = colors.tertiaryText,
                        modifier = Modifier.padding(horizontal = InboxHomeMetrics.edge + InboxHomeMetrics.cardPadding, vertical = 8.dp),
                    )
                }
                val noticeTitle = failure?.title ?: switchNote?.title
                val noticeDetail = failure?.detail ?: switchNote?.detail
                OpenCodeNoticePresence(
                    if (noticeTitle != null) noticeTitle to noticeDetail else null,
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = InboxHomeMetrics.edge, vertical = 12.dp),
                ) { (title, detail) ->
                    OpenCodeNotice(title, detail = detail, modifier = Modifier.testTag("drawer-failure-notice"))
                }
            }
        }
    }
    DeleteInboxSelectionConfirmation(store, model, selection)
}
