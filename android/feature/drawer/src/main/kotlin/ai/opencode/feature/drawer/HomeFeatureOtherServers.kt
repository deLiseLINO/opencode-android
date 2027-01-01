package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.ExperimentalFeature
import ai.opencode.core.sharing.SharedKeys
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.cancellable
import ai.opencode.feature.drawer.HomeFeature.Action
import ai.opencode.feature.drawer.HomeFeature.State
import ai.opencode.server.CachedHomeSnapshot
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeLiveContentEvent
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.OpenCodeServerEvent
import ai.opencode.server.ServerLinkClient
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.completeHomeSnapshot
import ai.opencode.server.model.OpenCodeHomeSnapshot
import ai.opencode.server.model.OpenCodeSession
import ai.opencode.server.model.SessionActivity
import ai.opencode.server.model.keepingFirstPrompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Inbox Home: another saved server's sessions, as its own stream keeps them. */
data class OtherServerFeed(
    val server: OpenCodeServer,
    val snapshot: OpenCodeHomeSnapshot,
    /** Roots waiting on the reader. */
    val attention: Set<String> = emptySet(),
    /** This server's archived sessions (newest first), loaded alongside its snapshot. */
    val archived: List<OpenCodeSession> = emptyList(),
    /** Whether this server answered live during the current run (cached-only feeds stay false). */
    val isLive: Boolean = false,
    /** Run-state events received while a snapshot refresh is in flight, applied over the response. */
    val pendingRunChanges: Map<String, Boolean> = emptyMap(),
    /** Whether an attention read is due even if the session list itself hasn't changed. */
    val attentionDirty: Boolean = false,
) {
    val busy: Set<String> by lazy {
        if (snapshot.activeSessionIDs.isEmpty()) emptySet()
        else SessionActivity.ancestors(snapshot.activeSessionIDs, snapshot.activeSessionParents.orEmpty())
    }

    /** As [HomeFeature.Companion.attentionDirectories]: only running and already flagged roots can hold a request. */
    val attentionDirectories: List<String> by lazy {
        val seen = HashSet<String>()
        snapshot.sessions
            .filter { it.id in busy || it.id in attention }
            .sortedByDescending { it.updatedAt }
            .mapNotNull { if (seen.add(it.directory)) it.directory else null }
            .take(attentionDirectoryLimit)
    }

    fun updatingSessions(transform: (List<OpenCodeSession>) -> List<OpenCodeSession>): OtherServerFeed =
        copy(snapshot = snapshot.copy(sessions = transform(snapshot.sessions)))

    fun updatingSession(id: String, change: (OpenCodeSession) -> OpenCodeSession): OtherServerFeed =
        updatingSessions { sessions -> sessions.map { if (it.id == id) change(it) else it } }

    fun dropping(id: String): OtherServerFeed =
        updatingSessions { sessions -> sessions.filterNot { it.id == id } }.copy(
            archived = archived.filterNot { it.id == id },
            attention = attention - id,
            pendingRunChanges = pendingRunChanges - id,
        )

    fun recordingParent(childID: String, parentID: String): OtherServerFeed {
        val current = snapshot.activeSessionParents.orEmpty()
        if (current[childID] == parentID) return this
        val merged = mergeParents(current, mapOf(childID to parentID), snapshot.activeSessionIDs)
        return copy(snapshot = snapshot.copy(activeSessionParents = merged))
    }

    fun rootFor(sessionID: String): String = SessionActivity.root(sessionID, snapshot.activeSessionParents.orEmpty())
}

private fun mergeParents(
    existing: Map<String, String>,
    incoming: Map<String, String>,
    activeSessionIDs: Set<String>,
): Map<String, String>? {
    if (existing.isEmpty() && incoming.isEmpty()) return null
    val merged = HashMap<String, String>(existing.size + incoming.size)
    merged.putAll(existing)
    merged.putAll(incoming)
    val trimmed = if (merged.size > HomeFeature.parentLinkLimit) {
        SessionActivity.ancestry(activeSessionIDs, merged)
    } else {
        merged
    }
    return trimmed.takeIf { it.isNotEmpty() }
}

private val otherServerStreamPauses = listOf(1.seconds, 2.seconds, 5.seconds, 10.seconds, 30.seconds)

/** Events that move another server's list or a row's status; the rest of its stream is dropped. */
private val OpenCodeServerEvent.movesInboxRow: Boolean
    get() = when (this) {
        OpenCodeServerEvent.Connected,
        is OpenCodeServerEvent.ExecutionStarted,
        is OpenCodeServerEvent.ExecutionEnded,
        is OpenCodeServerEvent.SessionCreated,
        is OpenCodeServerEvent.SessionRenamed,
        is OpenCodeServerEvent.SessionDeleted,
        is OpenCodeServerEvent.SessionArchiveChanged,
        is OpenCodeServerEvent.SessionViewChanged,
        is OpenCodeServerEvent.AttentionChanged,
        is OpenCodeServerEvent.SessionMoved,
        is OpenCodeServerEvent.ProjectUpdated,
        -> true
        is OpenCodeServerEvent.ContentBatch -> events.any { it is OpenCodeLiveContentEvent.StepStarted }
        else -> false
    }

/** The saved servers Inbox Home lists besides this one. */
private fun desiredOtherServers(state: State): List<OpenCodeServer> {
    if (!dependency(ExperimentalFeatures)(ExperimentalFeature.inboxHome)) return emptyList()
    val hidden = shared(SharedKeys.sessionListHiddenServerIDs).value
    val current = state.server.persistenceID
    return shared(ServerSharedKeys.savedServers).value.filter { it.persistenceID != current && it.persistenceID !in hidden }
}

/**
 * Inbox Home: one event stream per other saved server while the app is on screen. Starting, a
 * return to the app, a network reroute and a change of server line the streams up with the saved
 * servers; leaving the app stops them all.
 */
internal fun followingOtherServers(before: State, state: State, action: Action): HomeReduced {
    if (action == Action.SceneEnteredBackground) {
        if (state.otherServerStreams.isEmpty()) return Reduced(state)
        AppLog.stream.info { "Other servers' streams stopped count=${state.otherServerStreams.size}" }
        val cancels = state.otherServerStreams.flatMap {
            listOf(
                Effect.cancel(HomeFeature.CancelID.OtherServerEvents(it)),
                Effect.cancel(HomeFeature.CancelID.OtherServerRefresh(it)),
                Effect.cancel(HomeFeature.CancelID.OtherServerAttention(it)),
            )
        }
        return Reduced(state.copy(otherServerStreams = emptySet()), Effect.merge(cancels))
    }
    if (action == Action.NetworkRerouted) {
        val desired = desiredOtherServers(state)
        if (desired.isEmpty()) return Reduced(state)
        val ids = desired.mapTo(LinkedHashSet()) { it.persistenceID }
        val stopped = state.otherServerStreams - ids
        val feeds = state.otherServerFeeds.mapValues { (_, feed) -> feed.copy(isLive = false) }
        val effects = stopped.flatMap {
            listOf(
                Effect.cancel(HomeFeature.CancelID.OtherServerEvents(it)),
                Effect.cancel(HomeFeature.CancelID.OtherServerRefresh(it)),
                Effect.cancel(HomeFeature.CancelID.OtherServerAttention(it)),
            )
        } + desired.flatMap { listOf(otherServerRefresh(it), otherServerStream(it)) }
        return Reduced(state.copy(otherServerFeeds = feeds, otherServerStreams = ids), Effect.merge(effects))
    }
    val wakes = action == Action.Task || action == Action.SceneBecameActive ||
        before.server.persistenceID != state.server.persistenceID
    if (!wakes) return Reduced(state)
    val desired = desiredOtherServers(state)
    val ids = desired.mapTo(LinkedHashSet()) { it.persistenceID }
    val stopped = state.otherServerStreams - ids
    val started = desired.filter { it.persistenceID !in state.otherServerStreams }
    if (stopped.isEmpty() && started.isEmpty() && state.otherServerFeeds.keys == ids) return Reduced(state)
    val cached = shared(ServerSharedKeys.cachedHomeSnapshots).value
    val feeds = LinkedHashMap<String, OtherServerFeed>()
    for (server in desired) {
        val id = server.persistenceID
        val existing = state.otherServerFeeds[id]
        feeds[id] = when {
            existing != null && action == Action.SceneBecameActive ->
                // Run state from before going away may be stale; the fresh read restores what's still running.
                existing.copy(server = server, isLive = false, pendingRunChanges = emptyMap())
            existing != null -> existing.copy(server = server)
            // A cached run state may be long over: the stream's first read brings the live one.
            else -> cached[id]?.let { OtherServerFeed(server, it.snapshot.copy(activeSessionIDs = emptySet())) } ?: continue
        }
    }
    if (started.isNotEmpty() || stopped.isNotEmpty()) {
        AppLog.stream.info { "Other servers' streams started=${started.size} stopped=${stopped.size}" }
    }
    val effects = stopped.flatMap {
        listOf(
            Effect.cancel(HomeFeature.CancelID.OtherServerEvents(it)),
            Effect.cancel(HomeFeature.CancelID.OtherServerRefresh(it)),
            Effect.cancel(HomeFeature.CancelID.OtherServerAttention(it)),
        )
    } + started.flatMap { server ->
        val carriedLive = action != Action.SceneBecameActive && state.otherServerFeeds[server.persistenceID]?.isLive == true
        if (carriedLive) listOf(otherServerStream(server))
        else listOf(otherServerRefresh(server), otherServerStream(server))
    }
    return Reduced(state.copy(otherServerFeeds = feeds, otherServerStreams = ids), Effect.merge(effects))
}

/** Another server's stream, reconnecting after 1, 2, 5, 10 then every 30 seconds. A 401 stops it. */
private fun otherServerStream(server: OpenCodeServer): Effect<Action> {
    val events = dependency(OpenCodeClient).events
    val link = dependency(ServerLinkClient)
    val clock = dependency(Clock)
    val id = server.persistenceID
    return Effect.run<Action> { send ->
        var failures = 0
        while (currentCoroutineContext().isActive) {
            var target: OpenCodeServer? = null
            var connected = false
            try {
                val routed = link.route(server)
                target = routed
                events(routed).collect { event ->
                    if (event == OpenCodeServerEvent.Connected) {
                        connected = true
                        failures = 0
                        link.adopt(routed)
                        link.noteStreamActivity(routed)
                    } else if (connected) {
                        link.noteStreamActivity(routed)
                    }
                    if (event.movesInboxRow) send(Action.OtherServerEvent(server, event))
                }
                if (currentCoroutineContext().isActive) send(Action.OtherServerStreamEnded(server))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                if (error is OpenCodeClientError && error.statusCode == HomeFeature.credentialsRejectedStatus) {
                    AppLog.stream.notice { "Other server's stream stopped: the server rejected the credentials" }
                    send(Action.OtherServerStreamEnded(server, credentialsRejected = true))
                    return@run
                }
                val reason = (error as? OpenCodeClientError)?.let { e -> e.statusCode?.let { "HTTP $it" } ?: e.transport?.rawValue }
                AppLog.stream.notice { "Other server's stream ended: ${reason ?: error::class.simpleName}" }
                if (currentCoroutineContext().isActive) send(Action.OtherServerStreamEnded(server))
            } finally {
                if (connected) target?.let { link.noteStreamEnded(it) }
            }
            if (!currentCoroutineContext().isActive) return@run
            clock.sleep(otherServerStreamPauses[minOf(failures, otherServerStreamPauses.lastIndex)])
            failures += 1
        }
    }.cancellable(HomeFeature.CancelID.OtherServerEvents(id), cancelInFlight = true)
}

/** Reads another server's list, active subagent ancestry and archived sessions, then who waits on the reader. */
private fun otherServerRefresh(server: OpenCodeServer): Effect<Action> {
    val client = dependency(OpenCodeClient)
    val clock = dependency(Clock)
    return Effect.run<Action> { send ->
        clock.sleep(250.milliseconds)
        val (snapshot, archived) = try {
            coroutineScope {
                val archivedTask = async {
                    try {
                        client.archivedSessions(server, "", InboxSidebarFeature.ARCHIVED_LIMIT)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        null
                    }
                }
                val snap = client.completeHomeSnapshot(server)
                snap to archivedTask.await()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            AppLog.network.notice { "Other server's sessions not read status=${(error as? OpenCodeClientError)?.statusCode ?: 0}" }
            return@run
        }
        send(Action.OtherServerFeedLoaded(server, snapshot, archived))
    }.cancellable(HomeFeature.CancelID.OtherServerRefresh(server.persistenceID), cancelInFlight = true)
}

private fun otherServerAttention(feed: OtherServerFeed): Effect<Action> {
    val directories = feed.attentionDirectories
    if (directories.isEmpty()) {
        return if (feed.attention.isEmpty()) Effect.none() else Effect.send(Action.OtherServerAttentionLoaded(feed.server, emptySet()))
    }
    val client = dependency(OpenCodeClient)
    val roots = feed.snapshot.sessions.filter { it.parentID == null }
    return Effect.run<Action> { send ->
        val ids = try {
            client.homeAttention(feed.server, roots, directories)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return@run
        }
        send(Action.OtherServerAttentionLoaded(feed.server, ids))
    }.cancellable(HomeFeature.CancelID.OtherServerAttention(feed.server.persistenceID), cancelInFlight = true)
}

/** Keeps another server's list for the session list and the next launch, with the first prompts already learned. */
internal fun cachingOtherServerSnapshot(state: State, server: OpenCodeServer, snapshot: OpenCodeHomeSnapshot): OpenCodeHomeSnapshot? {
    val id = server.persistenceID
    val saved = shared(ServerSharedKeys.savedServers).value.any { it.persistenceID == id }
    if (!saved || id == state.server.persistenceID) return null
    val snapshots = shared(ServerSharedKeys.cachedHomeSnapshots)
    val existing = snapshots.value[id]
    val known = existing?.snapshot?.sessions.orEmpty()
    val kept = snapshot.copy(sessions = snapshot.sessions.keepingFirstPrompts(known))
    val now = dependency(HomeSnapshotDate).now()
    val feed = state.otherServerFeeds[id]
    val attention = if (feed?.isLive == true) feed.attention.ifEmpty { null } else existing?.attentionSessionIDs
    val questions = existing?.questionSessionIDs?.intersect(attention.orEmpty())?.ifEmpty { null }
    val changed = existing?.snapshot != kept || existing.attentionSessionIDs != attention || existing.questionSessionIDs != questions
    val age = existing?.capturedAt?.let { now.toEpochMilli() - it.toEpochMilli() }
    val recentlyStamped = age != null && age >= 0 && age < HomeFeature.snapshotStampInterval.inWholeMilliseconds
    if (!changed && recentlyStamped && kept.activeSessionIDs.isEmpty()) return kept
    snapshots.update { it + (id to CachedHomeSnapshot(id, kept, now, attention, questions)) }
    return kept
}

internal fun reduceOtherServers(state: State, action: Action): HomeReduced {
    when (action) {
        is Action.OtherServerFeedLoaded -> {
            val id = action.server.persistenceID
            if (id !in state.otherServerStreams) return Reduced(state)
            val previous = state.otherServerFeeds[id]
            val incoming = cachingOtherServerSnapshot(state, action.server, action.snapshot) ?: return Reduced(state)
            // Apply run-state events that arrived while this refresh was in flight, and preserve
            // known parent links so a running subagent never briefly un-lights its root.
            var active = incoming.activeSessionIDs
            for ((sessionID, running) in previous?.pendingRunChanges.orEmpty()) {
                active = if (running) active + sessionID else active - sessionID
            }
            val parents = mergeParents(
                existing = previous?.snapshot?.activeSessionParents.orEmpty(),
                incoming = incoming.activeSessionParents.orEmpty(),
                activeSessionIDs = active,
            )
            val reconciled = incoming.copy(activeSessionIDs = active, activeSessionParents = parents)
            val attentionDirty = previous?.attentionDirty == true
            val feed = OtherServerFeed(
                server = action.server,
                snapshot = reconciled,
                attention = previous?.attention.orEmpty(),
                archived = action.archived ?: previous?.archived.orEmpty(),
                isLive = true,
                pendingRunChanges = emptyMap(),
                attentionDirty = false,
            )
            if (feed == previous && !attentionDirty) return Reduced(state)
            val next = if (feed == previous) state else state.copy(otherServerFeeds = state.otherServerFeeds + (id to feed))
            return Reduced(next, otherServerAttention(feed))
        }

        is Action.OtherServerAttentionLoaded -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id] ?: return Reduced(state)
            if (feed.attention == action.sessionIDs && !feed.attentionDirty) return Reduced(state)
            return Reduced(state.copy(otherServerFeeds = state.otherServerFeeds + (id to feed.copy(attention = action.sessionIDs, attentionDirty = false))))
        }

        is Action.OtherServerStreamEnded -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id]
            val streams = if (action.credentialsRejected) state.otherServerStreams - id else state.otherServerStreams
            val updatedFeeds = if (feed != null && (feed.isLive || feed.snapshot.activeSessionIDs.isNotEmpty())) {
                state.otherServerFeeds + (id to feed.copy(
                    isLive = false,
                    pendingRunChanges = emptyMap(),
                    snapshot = feed.snapshot.copy(activeSessionIDs = emptySet()),
                ))
            } else {
                state.otherServerFeeds
            }
            val next = if (streams == state.otherServerStreams && updatedFeeds === state.otherServerFeeds) {
                state
            } else {
                state.copy(otherServerFeeds = updatedFeeds, otherServerStreams = streams)
            }
            return Reduced(next)
        }

        is Action.OtherServerEvent -> {
            val id = action.server.persistenceID
            if (id !in state.otherServerStreams) return Reduced(state)
            val feed = state.otherServerFeeds[id]
            val event = action.event
            var s = state
            var refreshes = true
            var checksAttention = false
            val next = when (event) {
                OpenCodeServerEvent.Connected -> feed?.copy(isLive = true, pendingRunChanges = emptyMap())
                is OpenCodeServerEvent.SessionCreated -> {
                    val parentID = event.parentID
                    if (parentID != null) {
                        refreshes = false
                        feed?.recordingParent(event.sessionID, parentID)
                    } else {
                        feed
                    }
                }
                is OpenCodeServerEvent.SessionViewChanged -> {
                    refreshes = false
                    val key = "$id|${event.sessionID}"
                    if (key in s.manuallyUnreadSessionKeys) s = s.updatingManuallyUnreadSessionKeys { it - key }
                    feed?.updatingSession(event.sessionID) { it.copy(viewedMilliseconds = maxOf(it.viewedMilliseconds ?: 0, event.idle)) }
                }
                is OpenCodeServerEvent.SessionRenamed -> {
                    refreshes = false
                    feed?.updatingSession(event.sessionID) { it.copy(serverTitle = event.title) }
                }
                is OpenCodeServerEvent.ExecutionStarted ->
                    feed?.copy(
                        snapshot = feed.snapshot.copy(activeSessionIDs = feed.snapshot.activeSessionIDs + event.sessionID),
                        pendingRunChanges = feed.pendingRunChanges + (event.sessionID to true),
                    )
                is OpenCodeServerEvent.ExecutionEnded ->
                    feed?.copy(
                        snapshot = feed.snapshot.copy(activeSessionIDs = feed.snapshot.activeSessionIDs - event.sessionID),
                        pendingRunChanges = feed.pendingRunChanges + (event.sessionID to false),
                    )
                is OpenCodeServerEvent.SessionDeleted -> feed?.dropping(event.sessionID)
                is OpenCodeServerEvent.SessionArchiveChanged -> if (event.isArchived) feed?.dropping(event.sessionID) else feed
                is OpenCodeServerEvent.AttentionChanged -> {
                    checksAttention = true
                    val asked = event.askedSessionID
                    if (feed != null && asked != null) {
                        val root = feed.rootFor(asked)
                        if (feed.snapshot.sessions.any { it.id == root }) {
                            feed.copy(attention = feed.attention + root, attentionDirty = true)
                        } else {
                            feed.copy(attentionDirty = true)
                        }
                    } else {
                        feed?.copy(attentionDirty = true)
                    }
                }
                is OpenCodeServerEvent.ContentBatch -> {
                    // A step in a session already known to run changes nothing on its row; otherwise
                    // mark it running right away so the inbox doesn't wait for the snapshot round-trip.
                    if (feed != null && event.sessionID in feed.busy) {
                        refreshes = false
                        feed
                    } else {
                        feed?.copy(
                            snapshot = feed.snapshot.copy(activeSessionIDs = feed.snapshot.activeSessionIDs + event.sessionID),
                            pendingRunChanges = feed.pendingRunChanges + (event.sessionID to true),
                        )
                    }
                }
                else -> feed
            }
            if (next != null && next != feed) s = s.copy(otherServerFeeds = s.otherServerFeeds + (id to next))
            val effects = buildList {
                if (refreshes) add(otherServerRefresh(action.server))
                if (checksAttention && next != null) add(otherServerAttention(next))
            }
            return Reduced(s, if (effects.isEmpty()) Effect.none() else Effect.merge(effects))
        }

        is Action.OtherServerMarkRead -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id] ?: return Reduced(state)
            val session = feed.snapshot.sessions.firstOrNull { it.id == action.sessionID } ?: return Reduced(state)
            val key = "$id|${session.id}"
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.selection)
            var s = state
            if (s.sessionReadDates[key] != session.updatedAt) s = s.updatingSessionReadDates { it + (key to session.updatedAt) }
            if (key in s.manuallyUnreadSessionKeys) s = s.updatingManuallyUnreadSessionKeys { it - key }
            val idle = session.idleMilliseconds
            if (idle != null) {
                val updated = feed.updatingSession(session.id) { it.copy(viewedMilliseconds = maxOf(it.viewedMilliseconds ?: 0L, idle)) }
                s = s.copy(otherServerFeeds = s.otherServerFeeds + (id to updated))
                val client = dependency(OpenCodeClient)
                val server = action.server
                return Reduced(
                    s,
                    Effect.run {
                        runCatching { client.viewSession(server, session.id, idle) }
                    },
                )
            }
            return Reduced(s)
        }

        is Action.OtherServerMarkUnread -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id] ?: return Reduced(state)
            val session = feed.snapshot.sessions.firstOrNull { it.id == action.sessionID } ?: return Reduced(state)
            val key = "$id|${session.id}"
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.selection)
            var s = state.updatingSessionReadDates { it + (key to session.updatedAt.minusSeconds(1)) }
            if (session.idleMilliseconds != null) s = s.updatingManuallyUnreadSessionKeys { it + key }
            return Reduced(s)
        }

        is Action.OtherServerTogglePin -> {
            val key = "${action.server.persistenceID}|${action.sessionID}"
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.selection)
            return Reduced(
                if (key in state.pinnedSessionKeys) state.updatingPinnedSessionKeys { keys -> keys.filterNot { it == key } }
                else state.updatingPinnedSessionKeys { it + key },
            )
        }

        is Action.OtherServerToggleMute -> {
            val key = "${action.server.persistenceID}|${action.sessionID}"
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.selection)
            val s = if (key in state.mutedSessionKeys) state.updatingMutedSessionKeys { it - key }
            else state.updatingMutedSessionKeys { it + key }
            val server = action.server
            val notifications = dependency(ai.opencode.feature.system.notifications.SessionNotificationsClient)
            return Reduced(s, Effect.run { notifications.syncMuted(server) })
        }

        is Action.OtherServerToggleHidden -> {
            val key = "${action.server.persistenceID}|${action.sessionID}"
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.selection)
            return Reduced(
                if (state.isHiddenKey(key)) state.clearingHiddenKey(key)
                else state.updatingHiddenSessionKeys { it + key },
            )
        }

        is Action.OtherServerArchive -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id] ?: return Reduced(state)
            val session = feed.snapshot.sessions.firstOrNull { it.id == action.sessionID }
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.tap)
            val nowMs = dependency(ai.opencode.core.dependencies.DateClient).now().toEpochMilli()
            val archivedSession = session?.copy(archivedMilliseconds = nowMs)
            val updatedFeed = feed.dropping(action.sessionID).let { dropped ->
                if (archivedSession != null) dropped.copy(archived = listOf(archivedSession) + dropped.archived) else dropped
            }
            val next = state.copy(otherServerFeeds = state.otherServerFeeds + (id to updatedFeed))
            val client = dependency(OpenCodeClient)
            val server = action.server
            val sessionID = action.sessionID
            val title = action.title
            return Reduced(
                next,
                Effect.run { send ->
                    try {
                        client.archiveSession(server, sessionID)
                        // Re-fetch to mirror server's canonical archived timestamp.
                        send(Action.OtherServerEvent(server, OpenCodeServerEvent.SessionArchiveChanged(sessionID, isArchived = true)))
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: OpenCodeClientError) {
                        send(Action.OtherServerActionFailed(DrawerFailure(DrawerFailure.Action.archive, title, error.message)))
                    }
                },
            )
        }

        is Action.OtherServerUnarchive -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id] ?: return Reduced(state)
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.tap)
            val updatedFeed = feed.copy(archived = feed.archived.filterNot { it.id == action.sessionID })
            val next = state.copy(otherServerFeeds = state.otherServerFeeds + (id to updatedFeed))
            val client = dependency(OpenCodeClient)
            val server = action.server
            val sessionID = action.sessionID
            val title = action.title
            return Reduced(
                next,
                Effect.run { send ->
                    try {
                        client.unarchiveSession(server, sessionID)
                        send(Action.OtherServerEvent(server, OpenCodeServerEvent.SessionArchiveChanged(sessionID, isArchived = false)))
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: OpenCodeClientError) {
                        send(Action.OtherServerActionFailed(DrawerFailure(DrawerFailure.Action.unarchive, title, error.message)))
                    }
                },
            )
        }

        is Action.OtherServerDelete -> {
            val id = action.server.persistenceID
            val feed = state.otherServerFeeds[id] ?: return Reduced(state)
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.confirm)
            val updatedFeed = feed.dropping(action.sessionID)
            val key = "$id|${action.sessionID}"
            val next = state.copy(
                otherServerFeeds = state.otherServerFeeds + (id to updatedFeed),
                deletionError = null,
            )
                .updatingPinnedSessionKeys { keys -> keys.filterNot { it == key } }
                .updatingMutedSessionKeys { it - key }
                .clearingHiddenKey(key)
            val client = dependency(OpenCodeClient)
            val server = action.server
            val sessionID = action.sessionID
            val title = action.title
            return Reduced(
                next,
                Effect.run { send ->
                    try {
                        client.deleteSession(server, sessionID)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: OpenCodeClientError) {
                        send(Action.OtherServerActionFailed(DrawerFailure(DrawerFailure.Action.delete, title, error.message)))
                    }
                },
            )
        }

        is Action.OtherServerActionFailed -> {
            dependency(ai.opencode.core.haptics.HapticsClient).play(ai.opencode.core.haptics.Haptic.error)
            val clock = dependency(Clock)
            val next = state.copy(deletionError = action.failure.joining(state.deletionError))
            return Reduced(
                next,
                Effect.run<Action> { send ->
                    clock.sleep(5.seconds)
                    send(Action.ClearDeletionError)
                }.cancellable(HomeFeature.CancelID.DeletionError, cancelInFlight = true),
            )
        }

        else -> return Reduced(state)
    }
}
