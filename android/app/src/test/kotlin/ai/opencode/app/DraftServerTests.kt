package ai.opencode.app

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.TestClock
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.sharing.ExperimentalFeature
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.composer.ComposerFileAttachment
import ai.opencode.feature.drawer.HomeConnectionFeature
import ai.opencode.feature.drawer.HomeFeature
import ai.opencode.feature.drawer.OtherServerFeed
import ai.opencode.feature.drawer.keepingDraft
import ai.opencode.feature.session.pendingFiles
import ai.opencode.feature.session.withDraft
import ai.opencode.feature.session.withPendingFiles
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.model.OpenCodeHomeSnapshot
import ai.opencode.server.model.OpenCodeProject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Picking another server on a new session's draft. */
class DraftServerTests {
    @get:Rule val isolation = TestIsolationRule()

    private val shared = AppTestShared()
    private lateinit var effects: CoroutineScope
    private val laptop = OpenCodeServer(url = "http://192.168.1.20:4096", username = "opencode", password = "a", name = "Laptop")
    private val studio = OpenCodeServer(url = "http://10.0.0.4:4096", username = "opencode", password = "b", name = "Studio")
    private val studioProject = OpenCodeProject(id = "p1", name = "app", directory = "/studio/app")
    private val studioSnapshot = OpenCodeHomeSnapshot(listOf(studioProject), emptyList(), emptySet())

    @After fun stopEffects() {
        if (::effects.isInitialized) effects.skipInFlightEffects()
    }

    private fun drafting(text: String): AppFeature.State {
        shared.run {
            shared(ServerSharedKeys.savedServer).set(laptop)
            shared(ServerSharedKeys.savedServers).set(listOf(laptop, studio))
        }
        val home = shared.run { HomeFeature.State(laptop, emptySnapshot) }
        return shared.appState().copy(
            connection = AppFeature.State.Connection.Connected,
            home = home.copy(showsInbox = false, sessionDetail = home.sessionDetail?.withDraft(text)),
        ).load(laptop)
    }

    private fun TestScope.store(state: AppFeature.State, client: OpenCodeClient): TestStore<AppFeature.State, AppFeature.Action> {
        effects = detachedScope(coroutineContext)
        return shared.appStore(state, effects) {
            this[Clock] = TestClock()
            this[ExperimentalFeatures] = ExperimentalFeatures.enabling(setOf(ExperimentalFeature.inboxHome))
            this[OpenCodeClient] = client.copy(archivedSessions = { _, _, _ -> emptyList() })
        }.also { it.exhaustive = false }
    }

    private val pickStudio = AppFeature.Action.Home(HomeFeature.Action.Delegate(HomeFeature.DelegateAction.DraftServerTapped(studio)))

    @Test
    fun aLiveServerTakesTheDraftAtOnce() = runTest {
        val start = drafting("fix the tests")
        val feed = OtherServerFeed(server = studio, snapshot = studioSnapshot, isLive = true)
        val store = store(start.copy(home = start.home?.copy(otherServerFeeds = mapOf(studio.persistenceID to feed))), OpenCodeClient.testValue)
        store.send(pickStudio)
        val home = checkNotNull(store.state.home)
        assertEquals(studio, home.server)
        assertFalse("the draft stays on screen", home.showsInbox)
        assertEquals("fix the tests", home.sessionDetail?.draft)
        assertEquals("the project is the new server's", studioProject, home.sessionDetail?.draftProject)
    }

    @Test
    fun aServerThatHasToConnectTakesWhatWasTypedMeanwhile() = runTest {
        val gate = GatedHome()
        val store = store(drafting("fix"), gate.client())
        store.send(pickStudio)
        assertEquals(studio, store.state.home?.switchingTo)
        store.receiveCase<AppFeature.Action.HealthResponse>()
        gate.yield(studioSnapshot)
        gate.finish()
        store.receiveCase<AppFeature.Action.HomeResponse>()
        val home = checkNotNull(store.state.home)
        assertEquals(studio, home.server)
        assertFalse(home.showsInbox)
        assertEquals("fix", home.sessionDetail?.draft)
    }

    @Test
    fun aServerThatDoesNotAnswerLeavesTheDraftWhereItWas() = runTest {
        val store = store(drafting("fix"), OpenCodeClient.testValue.copy(health = { throw OpenCodeClientError("Offline") }))
        store.send(pickStudio)
        store.receiveCase<AppFeature.Action.HealthResponse>()
        val home = checkNotNull(store.state.home)
        assertEquals(laptop, home.server)
        assertNull(home.switchingTo)
        assertEquals("fix", home.sessionDetail?.draft)
        assertEquals(true, home.serverSwitchNote?.keepsDraft)
        store.send(AppFeature.Action.Home(HomeFeature.Action.ServerSwitchNoteActionTapped))
        store.receive(pickStudio)
        assertEquals("Try Again picks it again", studio, store.state.home?.switchingTo)
    }

    @Test
    fun filesUploadAgainAndAFinishedUploadShowsAsFailed() = shared.run {
        fun file(id: Long, status: ComposerFileAttachment.Status) =
            ComposerFileAttachment(id = UUID(0, id), name = "$id.json", mime = "application/json", size = 1, localPath = "/tmp/$id", status = status)
        val files = listOf(
            file(1, ComposerFileAttachment.Status.Uploading(sent = 1)),
            file(2, ComposerFileAttachment.Status.Uploaded("/laptop/2.json")),
        )
        val old = checkNotNull(drafting("").home)
        val previous = old.copy(sessionDetail = old.sessionDetail?.withPendingFiles(files))
        val moved = HomeFeature.State(studio, studioSnapshot).keepingDraft(previous).sessionDetail
        assertEquals(listOf(true, false), moved?.pendingFiles?.map { it.isUploading })
        assertEquals(listOf(false, true), moved?.pendingFiles?.map { it.isFailed })
    }

    @Test
    fun anOutageStillOpensADraftWhileAnotherServerIsSaved() = runTest {
        val start = drafting("")
        val home = checkNotNull(start.home)
        val offline = home.connection.copy(connectionStatus = HomeConnectionFeature.State.ConnectionStatus.disconnected)
        val store = store(start.copy(home = home.copy(showsInbox = true, connection = offline)), OpenCodeClient.testValue)
        store.send(AppFeature.Action.Home(HomeFeature.Action.NewSessionTapped))
        assertTrue(store.state.home?.showsInbox == false)
    }
}
