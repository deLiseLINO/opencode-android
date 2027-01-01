package ai.opencode.feature.drawer

import ai.opencode.core.strings.localized
import ai.opencode.feature.composer.UnsentDraft
import ai.opencode.feature.drawer.HomeFeature.State.Indicator
import ai.opencode.feature.drawer.HomeFeature.State.StatusSnapshot
import ai.opencode.feature.drawer.HomeFeature.State.StatusVisibility
import ai.opencode.feature.drawer.icons.OpenCodeProjectLookup
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.OpenCodeProject
import ai.opencode.server.model.OpenCodeSession
import androidx.compose.runtime.Immutable
import java.time.Instant

/** Inbox Home (experimental): the sessions as the desktop app's inbox, section by section. */
@Immutable
data class InboxHomeModel(
    val sections: List<InboxHomeSection>,
    /** Whether rows of more than one server show, so each names its server. */
    val showsServers: Boolean = false,
) {
    val isEmpty: Boolean get() = sections.isEmpty()

    fun section(kind: InboxHomeSection.Kind): InboxHomeSection? = sections.firstOrNull { it.kind == kind }

    companion object {
        /** Recent's settled rows shown before Show More; pins don't count. */
        const val RECENT_LIMIT = 10
    }
}

/** One section, in render order. Empty sections are left out of the model. */
@Immutable
data class InboxHomeSection(
    val kind: Kind,
    val rows: List<InboxHomeRow>,
    /** Recent: its pins, which lead and are always shown. */
    val pinnedCount: Int = 0,
) {
    enum class Kind {
        Drafts, NeedsAttention, Recent, Working, Archived;

        val isCollapsible: Boolean get() = this == Working || this == Archived
    }

    /** Recent's settled rows past [InboxHomeModel.RECENT_LIMIT]. */
    val hiddenCount: Int
        get() = if (kind == Kind.Recent) maxOf(0, rows.size - pinnedCount - InboxHomeModel.RECENT_LIMIT) else 0

    /** The rows on screen: a collapsed section shows none, Recent shows its first ten until expanded. */
    fun shownRows(expanded: Boolean): List<InboxHomeRow> = when {
        kind.isCollapsible -> if (expanded) rows else emptyList()
        kind == Kind.Recent && !expanded -> rows.take(pinnedCount + InboxHomeModel.RECENT_LIMIT)
        else -> rows
    }
}

/** One session (or unsent draft) as Inbox Home shows it. */
@Immutable
data class InboxHomeRow(
    val id: String,
    val title: String,
    val projectName: String,
    val project: OpenCodeProject,
    val status: Status,
    val pinned: Boolean,
    /** What the row's age counts from. */
    val since: Instant,
    val archived: Boolean,
    val isDraft: Boolean = false,
    /** Another saved server's session; null for this server's. */
    val server: OpenCodeServer? = null,
) {
    val isRemote: Boolean get() = server != null

    enum class Status { Attention, Working, Failed, Unread, Read }
}

/**
 * Inbox Home's slice of [HomeFeature.State]: equality on these references lets `store.observe`
 * skip rebuilding [InboxHomeModel] when unrelated state (e.g. a streaming transcript) changes.
 */
internal data class InboxHomeInputs(
    val server: OpenCodeServer,
    val sessions: List<OpenCodeSession>,
    val projects: List<OpenCodeProject>,
    val search: String,
    val searchResults: List<OpenCodeSession>?,
    val searchQuery: String?,
    val busySessionIDs: Set<String>,
    val attentionSessionIDs: Set<String>,
    val visibility: StatusVisibility,
    val pinnedSessionKeys: List<String>,
    val mutedSessionKeys: Set<String>,
    val manuallyUnreadSessionKeys: Set<String>,
    val hiddenSessionKeys: Set<String>,
    val sessionReadDates: Map<String, Instant>,
    val recentlyDeletedIDs: Set<String>,
    val inboxSidebarStatus: InboxSidebarFeature.Status,
    val otherServerFeeds: Map<String, OtherServerFeed>,
    val unsentDrafts: List<UnsentDraft>,
) {
    private fun visibleSessions(): List<OpenCodeSession> {
        if (search.isEmpty()) {
            val prefix = server.persistenceID + "|"
            val hidden = if (hiddenSessionKeys.isEmpty()) emptySet()
            else hiddenSessionKeys.mapNotNullTo(HashSet()) { if (it.startsWith(prefix)) it.removePrefix(prefix) else null }
            return sessions.filter { it.parentID == null && !it.isArchived && it.id !in hidden }
        }
        val local = sessions.filter { it.parentID == null && !it.isArchived && it.title.contains(search, ignoreCase = true) }
        val results = searchResults
        if (results.isNullOrEmpty()) return local
        val current = searchQuery == search.trim()
        val known = sessions.mapTo(HashSet()) { it.id }
        val extra = mutableListOf<OpenCodeSession>()
        for (result in results) {
            if (result.id in known || result.parentID != null || result.isArchived || result.id in recentlyDeletedIDs) continue
            if (!current && !result.title.contains(search, ignoreCase = true)) continue
            extra += result
        }
        return local + extra
    }

    fun toModel(): InboxHomeModel {
        val serverID = server.persistenceID
        val status = StatusSnapshot(
            serverID = serverID,
            visibility = visibility,
            busy = busySessionIDs,
            attention = attentionSessionIDs,
            mutedKeys = mutedSessionKeys,
            manuallyUnreadKeys = manuallyUnreadSessionKeys,
            readDates = sessionReadDates,
        )
        val lookup = OpenCodeProjectLookup(projects)
        val inbox = inboxSidebarStatus
        val pinned = pinnedSessionKeys.toHashSet()

        fun workingSince(session: OpenCodeSession): Instant {
            val busy = session.busyMilliseconds
            val idle = session.idleMilliseconds
            if (busy != null && (idle == null || idle <= busy)) return Instant.ofEpochMilli(busy)
            return session.updatedAt
        }

        fun row(session: OpenCodeSession, archived: Boolean): InboxHomeRow {
            val kind = when (status.indicator(session)) {
                Indicator.attention -> InboxHomeRow.Status.Attention
                Indicator.running -> InboxHomeRow.Status.Working
                Indicator.failed -> InboxHomeRow.Status.Failed
                Indicator.unread -> InboxHomeRow.Status.Unread
                Indicator.none -> InboxHomeRow.Status.Read
            }
            val since = when (kind) {
                InboxHomeRow.Status.Failed, InboxHomeRow.Status.Unread, InboxHomeRow.Status.Read ->
                    session.idleMilliseconds?.let(Instant::ofEpochMilli) ?: session.updatedAt
                InboxHomeRow.Status.Working, InboxHomeRow.Status.Attention -> workingSince(session)
            }
            val project = lookup.resolved(session)
            return InboxHomeRow(
                id = session.id,
                title = session.title,
                projectName = project.name,
                project = project,
                status = kind,
                pinned = "$serverID|${session.id}" in pinned,
                since = since,
                archived = archived,
            )
        }

        fun remoteRow(
            feed: OtherServerFeed,
            feedStatus: StatusSnapshot,
            feedLookup: OpenCodeProjectLookup,
            session: OpenCodeSession,
            archived: Boolean = false,
        ): InboxHomeRow {
            val kind = when (feedStatus.indicator(session)) {
                Indicator.attention -> InboxHomeRow.Status.Attention
                Indicator.running -> InboxHomeRow.Status.Working
                Indicator.failed -> InboxHomeRow.Status.Failed
                Indicator.unread -> InboxHomeRow.Status.Unread
                Indicator.none -> InboxHomeRow.Status.Read
            }
            val since = when (kind) {
                InboxHomeRow.Status.Failed, InboxHomeRow.Status.Unread, InboxHomeRow.Status.Read ->
                    session.idleMilliseconds?.let(Instant::ofEpochMilli) ?: session.updatedAt
                InboxHomeRow.Status.Working, InboxHomeRow.Status.Attention -> workingSince(session)
            }
            val project = feedLookup.resolved(session)
            return InboxHomeRow(
                id = session.id,
                title = session.title,
                projectName = project.name,
                project = project,
                status = kind,
                pinned = feedStatus.key(session.id) in pinned,
                since = since,
                archived = archived,
                server = feed.server,
            )
        }

        val listed = HashSet<String>()
        val active = ArrayList<InboxHomeRow>()
        val archivedRows = ArrayList<Pair<InboxHomeRow, Long>>()
        for (session in visibleSessions()) {
            listed += session.id
            if (session.id in inbox.archivedIDs) {
                archivedRows += row(session, archived = true) to Long.MAX_VALUE
            } else {
                active += row(session, archived = false)
            }
        }
        for (session in inbox.archived) {
            if (session.id in listed || session.id in inbox.unarchivingIDs || session.id in recentlyDeletedIDs) continue
            listed += session.id
            archivedRows += row(session, archived = true) to (session.archivedMilliseconds ?: 0L)
        }

        val query = search.trim()
        for (feed in otherServerFeeds.values) {
            val feedID = feed.server.persistenceID
            val feedStatus = StatusSnapshot(
                serverID = feedID,
                visibility = StatusVisibility.Live,
                busy = feed.busy,
                attention = feed.attention,
                mutedKeys = mutedSessionKeys,
                manuallyUnreadKeys = manuallyUnreadSessionKeys,
                readDates = sessionReadDates,
            )
            val feedLookup = OpenCodeProjectLookup(feed.snapshot.projects)
            for (session in feed.snapshot.sessions) {
                if (session.parentID != null || session.isArchived || session.id in listed) continue
                if (query.isEmpty() && "$feedID|${session.id}" in hiddenSessionKeys) continue
                if (query.isNotEmpty() && !session.title.contains(query, ignoreCase = true)) continue
                listed += session.id
                active += remoteRow(feed, feedStatus, feedLookup, session)
            }
            for (session in feed.archived) {
                if (session.parentID != null || session.id in listed) continue
                if (query.isNotEmpty() && !session.title.contains(query, ignoreCase = true)) continue
                listed += session.id
                archivedRows += remoteRow(feed, feedStatus, feedLookup, session, archived = true) to (session.archivedMilliseconds ?: 0L)
            }
        }

        val byKey = HashMap<String, InboxHomeRow>()
        for (row in active) byKey["${row.server?.persistenceID ?: serverID}|${row.id}"] = row
        for ((row, _) in archivedRows) byKey["${row.server?.persistenceID ?: serverID}|${row.id}"] = row
        val pins = pinnedSessionKeys.mapNotNull { byKey[it] }

        val needs = (active.asSequence() + archivedRows.asSequence().map { it.first })
            .filter { !it.pinned && it.status == InboxHomeRow.Status.Attention }
            .sortedBy { it.since }
            .toList()
        val settled = active
            .filter { !it.pinned && (it.status == InboxHomeRow.Status.Failed || it.status == InboxHomeRow.Status.Unread || it.status == InboxHomeRow.Status.Read) }
            .sortedByDescending { it.since }
        val working = active
            .filter { !it.pinned && it.status == InboxHomeRow.Status.Working }
            .sortedWith(compareBy<InboxHomeRow> { it.since }.thenBy { it.id })
        val archived = archivedRows
            .filter { (row, _) -> !row.pinned && row.status != InboxHomeRow.Status.Attention }
            .sortedByDescending { it.second }
            .map { it.first }

        val drafts = unsentDrafts.map { draft ->
            val placeholder = draft.placeholderSession
            val project = lookup.resolved(placeholder)
            InboxHomeRow(
                id = draft.sessionID,
                title = draft.title ?: localized(R.string.drawer_new_session),
                projectName = project.name,
                project = project,
                status = InboxHomeRow.Status.Read,
                pinned = false,
                since = draft.updatedAt,
                archived = false,
                isDraft = true,
            )
        }

        val sections = listOf(
            InboxHomeSection(InboxHomeSection.Kind.Drafts, drafts),
            InboxHomeSection(InboxHomeSection.Kind.NeedsAttention, needs),
            InboxHomeSection(InboxHomeSection.Kind.Working, working),
            InboxHomeSection(InboxHomeSection.Kind.Archived, archived),
            InboxHomeSection(InboxHomeSection.Kind.Recent, pins + settled, pinnedCount = pins.size),
        ).filter { it.rows.isNotEmpty() }
        val showsServers = sections.any { section -> section.rows.any { it.isRemote } }
        return InboxHomeModel(sections, showsServers)
    }
}

/** Timed hides wake only on their own server, so they don't hide another server's sessions. */
private val HomeFeature.State.inboxHiddenSessionKeys: Set<String>
    get() {
        if (sidebar.hiddenEntries.isEmpty()) return hiddenSessionKeys
        val prefix = server.persistenceID + "|"
        return hiddenSessionKeys + sidebar.hiddenEntries.filter { (key, entry) ->
            key.startsWith(prefix) || entry == SidebarHiddenEntry.Forever
        }.keys
    }

internal fun HomeFeature.State.inboxHomeInputs(): InboxHomeInputs = InboxHomeInputs(
    server = server,
    sessions = sessions,
    projects = projects,
    search = search,
    searchResults = sessionPages.search?.results,
    searchQuery = sessionPages.search?.query,
    busySessionIDs = busySessionIDs,
    attentionSessionIDs = attentionSessionIDs,
    visibility = statusSnapshot(busy = emptySet()).visibility,
    pinnedSessionKeys = pinnedSessionKeys,
    mutedSessionKeys = mutedSessionKeys,
    manuallyUnreadSessionKeys = manuallyUnreadSessionKeys,
    hiddenSessionKeys = inboxHiddenSessionKeys,
    sessionReadDates = sessionReadDates,
    recentlyDeletedIDs = recentlyDeletedIDs,
    inboxSidebarStatus = inboxSidebarStatus,
    otherServerFeeds = otherServerFeeds,
    unsentDrafts = unsentDrafts,
)

/**
 * The desktop inbox's sections, with Recent moved to the bottom: Drafts; Needs Attention (longest
 * waiting first); Working (earliest first); Archived (newest archive first); Recent (pins in pin
 * order, then finished sessions newest first). Pinned sessions stay in Recent whatever their state.
 */
fun HomeFeature.State.inboxHomeSections(): InboxHomeModel = inboxHomeInputs().toModel()
