package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.BrowserTab
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.MediaSessionMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.MediaTabsMessage
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.media.isTabOf
import com.pcremote.client.ui.media.jumpRows
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** M7.9 without a screen: the wire format and the view model of the Jump list. */
@OptIn(ExperimentalCoroutinesApi::class)
class JumpTabsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val stores = mutableListOf<ViewModelStore>()
    private val transport = LoopbackMockTransport()
    private val session = transport.mockSessionId

    private val brave = MediaSessionInfo("Brave", "Brave", "Aurora borealis in 4K", status = "playing", canJump = true)
    private val spotify = MediaSessionInfo("Spotify", "Spotify", "Night Drive", status = "paused", canJump = true)
    private val aurora = BrowserTab("3-1", "Brave", "Aurora borealis in 4K - YouTube", selected = true)
    private val football = BrowserTab("3-2", "Brave", "Football highlights - YouTube")
    private val snapshot = MediaStateMessage(true, listOf(brave, spotify), target = brave.id, canListTabs = true)
    private val listTabs = MediaSessionMessage(MediaSessionAction.LIST_TABS)

    private fun viewModel(): RemoteViewModel {
        val store = ViewModelStore().also { stores += it }
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100"))
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(transport, settings) { emptyList() } as T
        }
        return ViewModelProvider(store, factory)[RemoteViewModel::class.java].also { runPending() }
    }

    private fun runPending() = mainDispatcherRule.dispatcher.scheduler.runCurrent()

    private fun advance(ms: Long) {
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(ms)
        runPending()
    }

    private fun receive(message: ServerMessage) {
        transport.simulateServerMessage(message)
        runPending()
    }

    private fun sent(action: MediaSessionAction) =
        transport.getSentMessages().filterIsInstance<MediaSessionMessage>().filter { it.action == action }

    private fun feedbackOf(vm: RemoteViewModel): List<String> = mutableListOf<String>().also { seen ->
        TestScope(mainDispatcherRule.dispatcher).launch(start = CoroutineStart.UNDISPATCHED) {
            vm.videoFeedback.collect { seen += it }
        }
    }

    @After
    fun tearDown() {
        stores.forEach { it.clear() }
        runPending()
    }

    @Test
    fun wireFormat() {
        fun wire(message: MediaSessionMessage) =
            Json.parseToJsonElement(ProtocolJson.encodeToString(ClientMessage.serializer(), message)).toString()
        assertEquals("""{"type":"media_session","action":"list_tabs","session":null,"offset":0.0}""", wire(listTabs))
        assertEquals("""{"type":"media_session","action":"jump_tab","session":null,"offset":0.0,"tab":"3-2","fullscreen":true}""",
            wire(MediaSessionMessage(MediaSessionAction.JUMP_TAB, tab = "3-2", fullscreen = true)))
        val reply = ProtocolJson.decodeFromString(ServerMessage.serializer(),
            """{"type":"media_tabs","available":true,"complete":false,"tabs":[
                {"id":"3-1","app":"Brave","title":"Mix","state":"muted","selected":true,"under_cursor":true,
                 "display_id":"d","display_name":"TCL TV"},{"id":"3-2","app":"Brave","title":"B","state":"playing","selected":false}]}""")
        assertEquals(MediaTabsMessage(true, false, listOf(
            BrowserTab("3-1", "Brave", "Mix", "muted", true, true, "d", "TCL TV"),
            BrowserTab("3-2", "Brave", "B"))), reply)
        val old = ProtocolJson.decodeFromString(ServerMessage.serializer(), """{"type":"media_state","available":true}""")
        assertFalse((old as MediaStateMessage).canListTabs)
    }

    @Test
    fun theListShowsForTwoPlacesOrWhenThePcCouldNotCheckEveryTab() {
        val one = MediaUiState(available = true, loading = false, sessions = listOf(brave))
        assertFalse(one.hasJumpChoice)
        assertFalse(one.copy(canListTabs = true).hasJumpChoice)
        assertFalse("its own tab is no second place", one.copy(canListTabs = true, tabs = listOf(aurora)).hasJumpChoice)
        assertTrue(one.copy(canListTabs = true, tabs = listOf(aurora, football)).hasJumpChoice)
        assertTrue(one.copy(canListTabs = true, tabsComplete = false).hasJumpChoice)
        assertTrue(one.copy(sessions = listOf(brave, spotify)).hasJumpChoice)
        assertFalse(one.copy(canListTabs = true, tabsComplete = false, available = false).hasJumpChoice)
        assertFalse(one.copy(canListTabs = true, tabsComplete = false, sessions = listOf(brave.copy(status = "stopped"))).hasJumpChoice)
    }

    @Test
    fun aTabBelongsToTheSessionWithItsTitle() {
        assertTrue(isTabOf(aurora, brave))
        assertTrue(isTabOf(aurora, brave.copy(title = " aurora  Borealis in 4K - YouTube")))
        assertFalse(isTabOf(football, brave))
        assertFalse(isTabOf(aurora, brave.copy(app = "Chrome")))
        assertFalse(isTabOf(aurora, brave.copy(title = "")))
        assertFalse(isTabOf(aurora, brave.copy(title = "Aurora")))
    }

    @Test
    fun fullscreenChangesRefreshTabsEvenWithTheSameWindowsSession() {
        val vm = viewModel()
        vm.clockMs = { mainDispatcherRule.dispatcher.scheduler.currentTime }
        val normal = snapshot.copy(sessions = listOf(brave), videoFullscreen = false)
        receive(normal)
        receive(MediaTabsMessage(true, tabs = listOf(aurora, football)))
        assertEquals(2, vm.uiState.value.media.jumpRows().size)
        repeat(3) { receive(normal.copy(videoFullscreen = true)) }
        advance(RemoteViewModel.MEDIA_TABS_REFRESH_MS)
        assertEquals(2, sent(MediaSessionAction.LIST_TABS).size)
        receive(MediaTabsMessage(true, complete = false, tabs = listOf(aurora)))
        assertEquals(listOf(aurora.id), vm.uiState.value.media.jumpRows().map { it.id })
        assertFalse(vm.jumpToTab(football.id, false, session))
        repeat(3) { receive(normal) }
        advance(RemoteViewModel.MEDIA_TABS_REFRESH_MS)
        assertEquals(3, sent(MediaSessionAction.LIST_TABS).size)
        receive(MediaTabsMessage(true, tabs = listOf(aurora, football.copy(id = "fresh"))))
        assertEquals(listOf(aurora.id, "fresh"), vm.uiState.value.media.jumpRows().map { it.id })
    }

    @Test
    fun incompleteTabScanKeepsADistinctSecondSessionTargetable() {
        val vm = viewModel()
        val other = brave.copy(id = "Brave#2", title = "Football highlights")
        receive(snapshot.copy(sessions = listOf(brave, other), videoFullscreen = true))
        receive(MediaTabsMessage(true, complete = false, tabs = listOf(aurora)))
        assertEquals(listOf(aurora.id, other.id), vm.uiState.value.media.jumpRows().map { it.id })
        assertTrue(vm.chooseMedia(other.id, false, session))
        assertEquals(other.id, sent(MediaSessionAction.JUMP).single().session)
    }

    @Test
    fun lateTabsCannotResurrectAfterCapabilityLoss() {
        val vm = viewModel()
        receive(snapshot)
        receive(snapshot.copy(canListTabs = false))
        receive(MediaTabsMessage(true, tabs = listOf(football)))
        assertTrue(vm.uiState.value.media.tabs.isEmpty())
        assertFalse(vm.uiState.value.media.tabsLoading)
    }

    @Test
    fun manualListSatisfiesDelayedRefresh() {
        val vm = viewModel()
        vm.clockMs = { mainDispatcherRule.dispatcher.scheduler.currentTime }
        receive(snapshot)
        receive(MediaTabsMessage(true))
        receive(snapshot.copy(sessions = listOf(brave)))
        vm.requestMediaTabs(session)
        receive(MediaTabsMessage(true, tabs = listOf(aurora)))
        advance(RemoteViewModel.MEDIA_TABS_REFRESH_MS)
        assertEquals(2, sent(MediaSessionAction.LIST_TABS).size)
    }

    @Test
    fun tabsAreListedWhenThePlayersChangeAndWhenTheListOpensButNotWithEveryPoll() {
        val vm = viewModel()
        var now = 0L
        vm.clockMs = { now }
        fun lists() = sent(MediaSessionAction.LIST_TABS).size
        receive(snapshot.copy(canListTabs = false))
        vm.requestMediaTabs(session)
        assertEquals("not for a PC that doesn't know them", 0, lists())

        receive(snapshot)
        assertEquals(listOf(listTabs), sent(MediaSessionAction.LIST_TABS))
        assertTrue(vm.uiState.value.media.tabsLoading)
        receive(snapshot) // a poll's answer must not end the wait
        vm.requestMediaTabs(session) // nor start a second one
        assertTrue(vm.uiState.value.media.tabsLoading)
        receive(MediaTabsMessage(true, tabs = listOf(aurora, football)))
        repeat(5) { receive(snapshot) }
        assertEquals(1, lists())
        vm.uiState.value.media.run {
            assertEquals(listOf(aurora, football), tabs)
            assertFalse(tabsLoading)
            assertTrue(tabsComplete)
        }
        advance(5_000) // the time limit ended with the answer
        assertTrue(vm.uiState.value.media.tabsComplete)

        // Another video plays: list again, but not sooner than every 10 s.
        now = 4_000
        val next = snapshot.copy(sessions = listOf(brave.copy(title = "Football highlights"), spotify))
        receive(next)
        receive(next)
        assertEquals(1, lists())
        advance(RemoteViewModel.MEDIA_TABS_REFRESH_MS - 4_000)
        assertEquals(2, lists())
        assertEquals("the old answer stays meanwhile", listOf(aurora, football), vm.uiState.value.media.tabs)
        receive(MediaTabsMessage(true, tabs = listOf(football)))
        vm.requestMediaTabs(session) // opening the list doesn't wait
        assertEquals(3, lists())

        receive(snapshot.copy(canListTabs = false))
        assertTrue(vm.uiState.value.media.tabs.isEmpty())
    }

    @Test
    fun aPcThatDoesNotAnswerEndsTheWait() {
        val vm = viewModel()
        receive(snapshot)
        advance(RemoteViewModel.MEDIA_TABS_TIMEOUT_MS - 100)
        assertTrue(vm.uiState.value.media.tabsLoading)
        advance(200)
        vm.uiState.value.media.run { assertFalse(tabsLoading || tabsComplete) }
        receive(MediaTabsMessage(true, tabs = listOf(aurora))) // late, still good
        assertEquals(listOf(aurora), vm.uiState.value.media.tabs)

        vm.requestMediaTabs("old session")
        vm.uiState.value.media.run { assertFalse(tabsLoading || tabsComplete) }
        receive(MediaTabsMessage(available = false))
        assertFalse(vm.uiState.value.media.tabsComplete)
    }

    @Test
    fun aRowJumpsPinsItsPlayerAndSaysWhereTheCursorWent() {
        val vm = viewModel()
        val feedback = feedbackOf(vm)
        val tv = DisplayInfo("tv", "TCL TV", 0, 0, 1920, 1080, 1.0, 60.0, cursor = true)
        fun landed(detail: String) = receive(DisplaysMessage(true, listOf(tv.copy(id = "m", cursor = false), tv),
            result = "ok", jumpDetail = detail))
        receive(snapshot)
        assertTrue(vm.chooseMedia(spotify.id, fullscreen = true, expectedSession = session))
        assertEquals(spotify.id, vm.uiState.value.media.pinnedSession)
        assertEquals(MediaSessionMessage(MediaSessionAction.JUMP, session = spotify.id, fullscreen = true),
            sent(MediaSessionAction.JUMP).single())
        landed("focused")
        assertEquals("Spotify, TCL TV", vm.uiState.value.media.jumpedTo)
        advance(RemoteViewModel.JUMP_NOTICE_MS + 1)
        assertNull(vm.uiState.value.media.jumpedTo)

        assertTrue(vm.chooseMedia(spotify.id, fullscreen = false, expectedSession = session))
        assertEquals("picked twice stays picked", spotify.id, vm.uiState.value.media.pinnedSession)
        landed("cursor_only")
        assertNull("a problem is told instead", vm.uiState.value.media.jumpedTo)
        assertEquals(1, feedback.size)
        receive(DisplaysMessage(true, listOf(tv), result = "ok")) // a jump to a display, not to media
        assertNull(vm.uiState.value.media.jumpedTo)
        assertFalse(vm.chooseMedia("gone", fullscreen = false, expectedSession = session))

        val lost = snapshot.copy(sessions = listOf(brave, spotify.copy(canJump = false)))
        receive(lost)
        vm.selectMediaSession(null)
        assertFalse(vm.chooseMedia(spotify.id, fullscreen = false, expectedSession = session))
        assertEquals("it can still be controlled", spotify.id, vm.uiState.value.media.pinnedSession)
        receive(snapshot.copy(sessions = listOf(brave)))
        vm.chooseMedia(brave.id, fullscreen = false, expectedSession = session)
        assertNull("the only player needs no pin", vm.uiState.value.media.pinnedSession)
    }

    @Test
    fun jumpSendsTheTabAndPlaybackFollowsIt() {
        val vm = viewModel()
        val feedback = feedbackOf(vm)
        receive(snapshot)
        vm.requestMediaTabs(session)
        receive(MediaTabsMessage(true, tabs = listOf(aurora, football)))
        vm.selectMediaSession(brave.id)
        assertTrue(vm.jumpToTab("3-2", fullscreen = true, expectedSession = session))
        assertEquals("a pinned browser stays pinned", brave.id, vm.uiState.value.media.pinnedSession)
        vm.selectMediaSession(spotify.id)
        assertTrue(vm.jumpToTab("3-1", fullscreen = false, expectedSession = session))
        assertNull(vm.uiState.value.media.pinnedSession)
        assertEquals(listOf(MediaSessionMessage(MediaSessionAction.JUMP_TAB, tab = "3-2", fullscreen = true),
            MediaSessionMessage(MediaSessionAction.JUMP_TAB, tab = "3-1")), sent(MediaSessionAction.JUMP_TAB))

        transport.clearSentMessages()
        receive(DisplaysMessage(available = true, result = "ok", jumpDetail = "tab_activated"))
        advance(RemoteViewModel.TAB_SESSION_DELAY_MS + 1) // the new video shows before the next poll
        assertEquals(1, sent(MediaSessionAction.QUERY).size)
        assertTrue(feedback.isEmpty())
    }

    @Test
    fun aTabThatIsGoneSaysSo() {
        val vm = viewModel()
        val feedback = feedbackOf(vm)
        receive(snapshot)
        vm.requestMediaTabs(session)
        receive(MediaTabsMessage(true, tabs = listOf(aurora)))
        assertFalse(vm.jumpToTab("2-1", fullscreen = false, expectedSession = session))
        assertTrue(vm.jumpToTab(aurora.id, fullscreen = false, expectedSession = session))
        receive(MediaStateMessage(available = true, result = "jump_failed"))
        assertTrue(vm.jumpToMedia(spotify.id, session))
        receive(MediaStateMessage(available = true, result = "jump_failed"))
        assertEquals(listOf(RemoteViewModel.TAB_GONE, RemoteViewModel.TAB_GONE,
            "Couldn’t locate that player. Make its window visible and try again."), feedback)
    }

    @Test
    fun aLostConnectionClearsTheList() {
        val vm = viewModel()
        receive(snapshot)
        vm.requestMediaTabs(session)
        receive(MediaTabsMessage(true, tabs = listOf(aurora)))
        transport.simulateNetworkDrop()
        runPending()
        vm.uiState.value.media.run { assertTrue(tabs.isEmpty() && !canListTabs) }
    }
}
