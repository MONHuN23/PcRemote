package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.BrowserTab
import com.pcremote.client.protocol.ClientMessage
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
    fun arrowShowsForTwoSourcesOrAPcThatListsTabs() {
        val one = MediaUiState(available = true, loading = false, sessions = listOf(brave))
        assertFalse(one.hasJumpChoice)
        assertTrue(one.copy(canListTabs = true).hasJumpChoice)
        assertTrue(one.copy(sessions = listOf(brave, spotify)).hasJumpChoice)
        assertFalse(one.copy(canListTabs = true, available = false).hasJumpChoice)
        assertFalse(one.copy(canListTabs = true, sessions = listOf(brave.copy(status = "stopped"))).hasJumpChoice)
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
    fun tabsAreAskedForOnlyWhenTheListOpensOnAPcThatKnowsThem() {
        val vm = viewModel()
        receive(snapshot.copy(canListTabs = false))
        vm.requestMediaTabs(session)
        receive(snapshot)
        advance(10_000)
        assertTrue(sent(MediaSessionAction.LIST_TABS).isEmpty())

        vm.requestMediaTabs(session)
        assertEquals(listOf(listTabs), sent(MediaSessionAction.LIST_TABS))
        assertTrue(vm.uiState.value.media.tabsLoading)
        receive(snapshot) // a poll's answer must not end the wait
        assertTrue(vm.uiState.value.media.tabsLoading)
        receive(MediaTabsMessage(true, tabs = listOf(aurora, football)))
        receive(snapshot)
        vm.uiState.value.media.run {
            assertEquals(listOf(aurora, football), tabs)
            assertFalse(tabsLoading)
            assertTrue(tabsComplete)
        }
        advance(5_000) // the time limit ended with the answer
        assertTrue(vm.uiState.value.media.tabsComplete)

        vm.requestMediaTabs(session) // opened again: old ids are no longer valid
        assertTrue(vm.uiState.value.media.tabs.isEmpty())
    }

    @Test
    fun aPcThatDoesNotAnswerEndsTheWait() {
        val vm = viewModel()
        receive(snapshot)
        vm.requestMediaTabs(session)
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
