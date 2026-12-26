package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.strings.localized
import ai.opencode.feature.composer.ComposerFileAttachment
import ai.opencode.feature.composer.ComposerPersistence
import ai.opencode.feature.composer.syncAbsorbedDraft
import ai.opencode.feature.session.R as SessionR
import ai.opencode.feature.session.ServerConnectionNotice
import ai.opencode.feature.session.applySessionComposer
import ai.opencode.feature.session.canChooseProject
import ai.opencode.feature.session.isDraft
import ai.opencode.feature.session.sessionComposer
import ai.opencode.feature.session.withUnstartedUploadIDs
import ai.opencode.server.friendlyName

/**
 * This server's Home, opened on the draft [previous] had on screen. What was typed moves with it:
 * files upload again, and mentions stay as plain words, because both belong to the server left.
 * An upload that finished has no local copy to send again, so it shows as failed.
 */
fun HomeFeature.State.keepingDraft(previous: HomeFeature.State): HomeFeature.State {
    val old = previous.sessionDetail?.takeIf { it.canChooseProject } ?: return this
    if (previous.showsInbox || previous.catchUp != null) return this
    var s = if (sessionDetail?.isDraft == true) this else openingDraft(reason = "you picked another server")
    val composer = old.sessionComposer
    if (!composer.isEmpty) {
        val moved = composer.copy(
            files = composer.files.map {
                if (it.reference == null) {
                    it.copy(status = ComposerFileAttachment.Status.Uploading(sent = 0))
                } else {
                    it.copy(status = ComposerFileAttachment.Status.Failed(localized(SessionR.string.session_attachment_upload_failed)))
                }
            },
            chips = emptyList(),
            undoSnapshot = null,
        )
        s = s.updatingDetail { detail ->
            detail.applySessionComposer { it.appending(moved) }.withUnstartedUploadIDs(moved.files.filter { it.isUploading }.map { it.id })
        }
        val persistence = dependency(ComposerPersistence)
        persistence.clearDraft(previous.server.persistenceID, null, false)
        s.sessionDetail?.let { persistence.syncAbsorbedDraft(server.persistenceID, null, it.draftProject, it.sessionComposer) }
    }
    return s.updatingDetail {
        it.copy(isVisible = old.isVisible, isSceneActive = old.isSceneActive, isBackgrounded = old.isBackgrounded)
    }.copy(showsInbox = false).syncingTranscriptCover().markingTopScreen()
}

/** The server a draft couldn't move to, for the pill above its composer. */
internal val HomeFeature.State.draftSwitchNote: ServerSwitchNote?
    get() = serverSwitchNote?.takeIf { it.keepsDraft && switchingTo == null && sessionDetail?.isDraft == true }

internal val ServerSwitchNote.connectionNotice: ServerConnectionNotice
    get() = ServerConnectionNotice(
        kind = if (reason == ServerSwitchNote.Reason.SignInFailed) ServerConnectionNotice.Kind.signInFailed else ServerConnectionNotice.Kind.failed,
        serverName = server.friendlyName,
    )
