package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.ExperimentalFeature
import ai.opencode.core.sharing.SharedKey
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Reduced
import ai.opencode.feature.drawer.HomeFeature.Action
import ai.opencode.feature.drawer.HomeFeature.State
import ai.opencode.feature.drawer.catchup.CatchUpFeature
import kotlinx.serialization.Serializable

/** Inbox Home's folded sections and Recent's Show More, as desktop keeps `sidebar.inbox`. */
@Serializable
data class InboxHomeLayout(
    val workingExpanded: Boolean = true,
    val recentExpanded: Boolean = false,
    val archivedExpanded: Boolean = false,
) {
    fun isExpanded(kind: InboxHomeSection.Kind): Boolean = when (kind) {
        InboxHomeSection.Kind.Working -> workingExpanded
        InboxHomeSection.Kind.Recent -> recentExpanded
        InboxHomeSection.Kind.Archived -> archivedExpanded
        InboxHomeSection.Kind.Drafts, InboxHomeSection.Kind.NeedsAttention -> true
    }

    fun toggling(kind: InboxHomeSection.Kind): InboxHomeLayout = when (kind) {
        InboxHomeSection.Kind.Working -> copy(workingExpanded = !workingExpanded)
        InboxHomeSection.Kind.Recent -> copy(recentExpanded = !recentExpanded)
        InboxHomeSection.Kind.Archived -> copy(archivedExpanded = !archivedExpanded)
        InboxHomeSection.Kind.Drafts, InboxHomeSection.Kind.NeedsAttention -> this
    }

    companion object {
        val key = SharedKey.appStorage("inbox-home-layout", InboxHomeLayout())
    }
}

internal fun HomeFeature.reduceInboxHome(state: State, action: Action): HomeReduced = when (action) {
    Action.BackToInboxTapped -> {
        AppLog.app.info { "inbox home shows the inbox" }
        Reduced(state.copy(showsInbox = true, isDrawerOpen = false))
    }
    Action.InboxSwipedClosed -> {
        if (!state.showsInbox || state.sessionDetail == null) {
            Reduced(state)
        } else {
            AppLog.app.info { "inbox home swiped back to session" }
            Reduced(state.copy(showsInbox = false, isDrawerOpen = false))
        }
    }
    is Action.InboxHomeSectionToggled -> {
        shared(InboxHomeLayout.key).update { it.toggling(action.kind) }
        Reduced(state)
    }
    else -> Reduced(state)
}

/**
 * Inbox Home: what opens a session (a row, New Session, Catch Up, a notification, the voice agent)
 * takes the inbox away; leaving Catch Up brings it back. The drawer never opens.
 */
internal fun State.followingInboxHome(before: State, action: Action): State {
    val opened = detailGeneration != before.detailGeneration
    val shows = when {
        action == Action.PairedComputerOpened -> true
        // An uncached session opens once its navigation is ready; until then the inbox stays.
        action is Action.SessionTapped ->
            if (opened || topDetail?.session?.id == action.sessionID || unsentDraft(action.sessionID) != null) false else showsInbox
        action is Action.SessionNavigationReady -> if (opened && sessionDetail?.session?.id == action.sessionID) false else showsInbox
        action == Action.NewSessionTapped || action is Action.NewSessionInProjectTapped || action == Action.FirstComputerPaired ->
            if (opened) false else showsInbox
        action is Action.SystemActionOpened && !action.inBackground -> false
        drawerCloseRequests != before.drawerCloseRequests -> false
        // Catch Up's own reducer has already run: leaving it by Exit or its finish returns to the inbox.
        action is Action.CatchUp && (action.action == CatchUpFeature.Action.ExitTapped || action.action is CatchUpFeature.Action.Finished) -> true
        before.catchUp == null && catchUp != null -> false
        before.catchUp != null && catchUp == null -> action !is Action.CatchUp || action.action != CatchUpFeature.Action.OpenTapped
        else -> showsInbox
    }
    if (shows == showsInbox && !isDrawerOpen) return this
    if (!dependency(ExperimentalFeatures)(ExperimentalFeature.inboxHome)) return this
    if (shows != showsInbox) AppLog.app.info { "inbox home shows=${if (shows) "inbox" else "session"}" }
    return copy(showsInbox = shows, isDrawerOpen = false)
}
