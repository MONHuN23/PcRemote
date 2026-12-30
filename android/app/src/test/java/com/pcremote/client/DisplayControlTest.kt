package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ConfirmDisplayChangeMessage
import com.pcremote.client.protocol.DisplayChangePendingMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.SetDisplayConfigMessage
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusDisplayMessage
import com.pcremote.client.protocol.FocusIntent
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.GetDisplaysMessage
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.RenameDisplayMessage
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.display.displayDetails
import com.pcremote.client.ui.display.displayResultHint
import com.pcremote.client.ui.display.layoutRects
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** M5.2: wire format + ViewModel behaviour for the PC's displays (cursor jump / lock). */
@OptIn(ExperimentalCoroutinesApi::class)
class DisplayControlTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val stores = mutableListOf<ViewModelStore>()

    private val left = DisplayInfo("a-1", "DELL U2719D", -2560, 0, 2560, 1440, 1.0, 60.0)
    private val main = DisplayInfo("a-2", "LG 27GL850", 0, 0, 2560, 1440, 1.25, 144.0, primary = true, cursor = true)
    private val tv = DisplayInfo("a-3", "TCL TV", 2560, 0, 3840, 2160, 2.0, 60.0)
    private val three = DisplaysMessage(available = true, displays = listOf(left, main, tv))

    private fun connectedViewModel(transport: LoopbackMockTransport): RemoteViewModel {
        val store = ViewModelStore()
        stores += store
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100"))
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(transport, settings) { emptyList() } as T
        }
        val vm = ViewModelProvider(store, factory)[RemoteViewModel::class.java]
        runPending()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
        return vm
    }

    private fun runPending() = mainDispatcherRule.dispatcher.scheduler.runCurrent()

    private fun sent(transport: LoopbackMockTransport): List<ClientMessage> =
        transport.getSentMessages().filter {
            it is GetDisplaysMessage || it is FocusDisplayMessage || it is RenameDisplayMessage
        }

    @After
    fun tearDown() {
        stores.forEach { it.clear() }
    }

    // ---- wire format -----------------------------------------------------------------

    @Test
    fun clientMessages_matchWireContract() {
        fun json(m: ClientMessage) = Json.parseToJsonElement(ProtocolJson.encodeToString(ClientMessage.serializer(), m))
        assertEquals(Json.parseToJsonElement("""{"type":"get_displays"}"""), json(GetDisplaysMessage))
        assertEquals(
            Json.parseToJsonElement("""{"type":"focus_display","id":"a-3","lock":true,"jump":false}"""),
            json(FocusDisplayMessage("a-3", lock = true, jump = false)),
        )
        assertEquals(
            Json.parseToJsonElement("""{"type":"focus_display","id":null,"lock":false,"jump":false}"""),
            json(FocusDisplayMessage(null, lock = false, jump = false)),
        )
        assertEquals(
            Json.parseToJsonElement("""{"type":"rename_display","id":"a-3","name":"TV"}"""),
            json(RenameDisplayMessage("a-3", "TV")),
        )
        assertEquals(
            Json.parseToJsonElement("""{"type":"rename_display","id":"a-3","name":null}"""),
            json(RenameDisplayMessage("a-3", null)),
        )
    }

    @Test
    fun displaysMessage_decodesServerJson() {
        val raw = """{"type":"displays","available":true,"locked":"a-3","result":"ok","displays":[
            {"id":"a-3","name":"TCL TV","x":2560,"y":0,"width":3840,"height":2160,"scale":2.0,
             "refresh_hz":59.94,"primary":false,"cursor":true,"future_field":1}]}"""
        val msg = ProtocolJson.decodeFromString(ServerMessage.serializer(), raw) as DisplaysMessage
        assertEquals("a-3", msg.locked)
        assertEquals("ok", msg.result)
        val d = msg.displays.single()
        assertEquals("TCL TV", d.name)
        assertEquals("TCL TV", d.label)
        assertNull(d.nickname)
        assertFalse(d.canRename)
        assertEquals(59.94, d.refreshHz!!, 0.001)
        assertTrue(d.cursor)
        assertEquals("3840 × 2160 · 60 Hz · 200%", displayDetails(d))
        assertEquals("2560 × 1440 · 60 Hz · 100%", displayDetails(left))
    }

    // ---- ViewModel -------------------------------------------------------------------

    @Test
    fun connect_asksForDisplays_andTwoOrMoreShowTheButton() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        assertEquals(listOf<ClientMessage>(GetDisplaysMessage), sent(transport))
        assertFalse(vm.uiState.value.displays.hasChoice)

        transport.simulateServerMessage(DisplaysMessage(available = true, displays = listOf(main)))
        runPending()
        assertFalse(vm.uiState.value.displays.hasChoice) // one screen: nothing to choose

        transport.simulateServerMessage(three)
        runPending()
        val displays = vm.uiState.value.displays
        assertTrue(displays.hasChoice)
        assertEquals(listOf("a-1", "a-2", "a-3"), displays.displays.map { it.id })
        assertNull(vm.uiState.value.errorMessage)
    }

    @Test
    fun olderPc_unknownType_hidesFeatureWithoutBanner() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(ErrorMessage("UNKNOWN_TYPE", "Unknown message type: 'get_displays'"))
        runPending()
        assertFalse(vm.uiState.value.displays.supported)
        assertFalse(vm.uiState.value.displays.hasChoice)
        assertNull(vm.uiState.value.errorMessage)

        transport.clearSentMessages()
        vm.jumpToDisplay("a-3") // nothing to send to an old PC
        vm.setDisplayLock("a-3", true)
        assertTrue(sent(transport).isEmpty())
    }

    @Test
    fun renameOptimisticallyUpdatesAndFollowsThePcReply() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val renamable = listOf(left, main, tv.copy(canRename = true))
        transport.simulateServerMessage(three.copy(displays = renamable, locked = tv.id))
        runPending()
        transport.clearSentMessages()

        vm.renameDisplay(tv.id, "  TV  ")
        assertEquals("TV", vm.uiState.value.displays.lockedDisplay?.label)
        assertEquals("TCL TV", vm.uiState.value.displays.lockedDisplay?.name)
        assertEquals(listOf(RenameDisplayMessage(tv.id, "TV")), sent(transport))

        transport.simulateServerMessage(three.copy(displays = renamable, locked = tv.id, result = "failed"))
        runPending()
        assertEquals("TCL TV", vm.uiState.value.displays.lockedDisplay?.label)
        assertEquals("failed", vm.uiState.value.displays.lastResult)

        val named = tv.copy(canRename = true, nickname = "Living room")
        transport.simulateServerMessage(three.copy(displays = listOf(left, main, named), locked = tv.id))
        runPending()
        vm.renameDisplay(tv.id, " ")
        assertEquals("TCL TV", vm.uiState.value.displays.lockedDisplay?.label)
        assertEquals(RenameDisplayMessage(tv.id, null), sent(transport).last())
    }

    @Test
    fun olderPcWithoutRenameKeepsDisplayControlsAndHidesRename() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(three)
        runPending()
        transport.clearSentMessages()
        vm.renameDisplay(tv.id, "TV")
        assertTrue(sent(transport).isEmpty())

        val reported = three.copy(displays = listOf(left, main, tv.copy(canRename = true)))
        transport.simulateServerMessage(reported)
        runPending()
        vm.renameDisplay(tv.id, "TV")
        transport.simulateServerMessage(ErrorMessage("UNKNOWN_TYPE", "Unknown message type: 'rename_display'"))
        runPending()
        val displays = vm.uiState.value.displays
        assertTrue(displays.hasChoice)
        assertTrue(displays.displays.none { it.canRename })
        assertEquals("TCL TV", displays.displays.last().label)
        assertNull(vm.uiState.value.errorMessage)

        transport.simulateServerMessage(reported)
        runPending()
        assertTrue(vm.uiState.value.displays.displays.none { it.canRename })
    }

    @Test
    fun jumpAndLock_sendTheRightRequests_andFollowTheServer() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(three)
        runPending()
        transport.clearSentMessages()

        vm.jumpToDisplay("a-3")
        vm.setDisplayLock("a-3", true)
        assertEquals("a-3", vm.uiState.value.displays.locked) // instant feedback
        vm.jumpToDisplay("a-3") // jumping to the locked display keeps the lock
        vm.setDisplayLock("a-3", false)
        assertNull(vm.uiState.value.displays.locked)
        assertEquals(
            listOf(
                FocusDisplayMessage("a-3", lock = false, jump = true),
                FocusDisplayMessage("a-3", lock = true, jump = false),
                FocusDisplayMessage("a-3", lock = true, jump = true),
                FocusDisplayMessage(null, lock = false, jump = false),
            ),
            sent(transport),
        )

        transport.simulateServerMessage(three.copy(locked = "a-3", result = "ok"))
        runPending()
        assertEquals("a-3", vm.uiState.value.displays.locked) // the PC has the final word
        assertEquals(tv, vm.uiState.value.displays.lockedDisplay)

        transport.clearSentMessages()
        vm.jumpToDisplay("a-1") // another display: the lock goes
        assertEquals(listOf<ClientMessage>(FocusDisplayMessage("a-1", lock = false, jump = true)), sent(transport))
        assertNull(vm.uiState.value.displays.locked)
    }

    @Test
    fun disconnect_forgetsTheLock() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(three.copy(locked = "a-3"))
        runPending()
        assertEquals("a-3", vm.uiState.value.displays.locked)

        transport.simulateNetworkDrop()
        runPending()
        assertNull(vm.uiState.value.displays.locked)
    }

    @Test
    fun displaySheet_isExclusiveWithOtherCards_refreshesAndBlocksAutoKeyboard() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(three)
        runPending()

        vm.setMediaSheetOpen(true)
        transport.clearSentMessages()
        vm.toggleDisplaySheet()
        runPending()
        var state = vm.uiState.value
        assertTrue(state.isDisplaySheetOpen)
        assertFalse(state.isMediaSheetOpen)
        assertEquals(listOf<ClientMessage>(GetDisplaysMessage), sent(transport))

        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen) // the user is picking a display

        vm.toggleKeyboardSheet()
        state = vm.uiState.value
        assertTrue(state.isKeyboardSheetOpen)
        assertFalse(state.isDisplaySheetOpen)
    }

    @Test
    fun resultHints_andErrorResultKeepsList() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        vm.setDisplaySheetOpen(true)
        assertTrue(vm.uiState.value.displays.loading)
        transport.simulateServerMessage(three.copy(displays = listOf(left, main), result = "not_found"))
        runPending()
        val displays = vm.uiState.value.displays
        assertFalse(displays.loading)
        assertEquals("not_found", displays.lastResult)
        assertTrue(displayResultHint(displays.lastResult)!!.contains("gone"))
        assertNull(displayResultHint("ok"))
        assertNull(displayResultHint(null))
    }

    // ---- M5.3 display switching -------------------------------------------------------

    @Test
    fun switchMessages_matchWireContract() {
        fun json(m: ClientMessage) = Json.parseToJsonElement(ProtocolJson.encodeToString(ClientMessage.serializer(), m))
        assertEquals(
            Json.parseToJsonElement("""{"type":"set_display_config","action":"only","id":"a-3"}"""),
            json(SetDisplayConfigMessage("only", "a-3")),
        )
        assertEquals(
            Json.parseToJsonElement("""{"type":"set_display_config","action":"extend_all"}"""),
            json(SetDisplayConfigMessage("extend_all")),
        )
        assertEquals(
            Json.parseToJsonElement("""{"type":"confirm_display_change","keep":false}"""),
            json(ConfirmDisplayChangeMessage(false)),
        )
        val pending = ProtocolJson.decodeFromString(
            ServerMessage.serializer(), """{"type":"display_change_pending","seconds":15}""",
        )
        assertEquals(DisplayChangePendingMessage(15), pending)
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json)
        assertEquals(DisplayChangePendingMessage(15, remainingMs = 14_980),
            read("""{"type":"display_change_pending","seconds":15,"remaining_ms":14980}"""))
        assertEquals("not_restored", (read(
            """{"type":"displays","available":true,"displays":[],"locked":null,"result":"failed","change_detail":"not_restored"}""",
        ) as DisplaysMessage).changeDetail)
    }

    @Test
    fun pendingChange_showsCountdown_andClearsOnConfirmedOrReverted() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        vm.clockMs = { mainDispatcherRule.dispatcher.scheduler.currentTime }
        transport.simulateServerMessage(three)
        runPending()
        transport.clearSentMessages()

        assertTrue(vm.switchDisplays("only", "a-3"))
        assertEquals(listOf<ClientMessage>(SetDisplayConfigMessage("only", "a-3")),
            transport.getSentMessages().filter { it is SetDisplayConfigMessage })

        transport.simulateServerMessage(DisplayChangePendingMessage(15))
        runPending()
        var state = vm.uiState.value
        assertEquals(15, state.displays.pendingRevertSeconds)
        assertTrue(state.isDisplaySheetOpen) // Keep / Revert must be visible
        assertFalse(vm.switchDisplays("extend_all")) // one change at a time

        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(3_000)
        runPending()
        assertEquals(12, vm.uiState.value.displays.pendingRevertSeconds)

        vm.confirmDisplayChange(false)
        assertTrue(transport.getSentMessages().contains(ConfirmDisplayChangeMessage(false)))
        transport.simulateServerMessage(three.copy(result = "reverted"))
        runPending()
        state = vm.uiState.value
        assertNull(state.displays.pendingRevertSeconds)
        assertTrue(displayResultHint(state.displays.lastResult)!!.contains("previous"))
        assertTrue(vm.switchDisplays("extend_all")) // free again
    }

    // ---- layout map ------------------------------------------------------------------

    @Test
    fun layoutRects_keepsTheDesktopShapeLeftToRight() {
        val rects = layoutRects(listOf(left, main, tv), width = 890f, height = 64f, gap = 0f)
        assertEquals(3, rects.size)
        // Desktop is 8960 x 2160 px -> scale = min(890/8960, 64/2160) = 64/2160.
        val scale = 64f / 2160f
        val offsetX = (890f - 8960f * scale) / 2f
        assertEquals(offsetX, rects[0].left, 0.01f)
        assertEquals(rects[0].right, rects[1].left, 0.01f)
        assertEquals(rects[1].right, rects[2].left, 0.01f)
        assertEquals(64f, rects[2].height, 0.01f)
        assertEquals(1440f * scale, rects[0].height, 0.01f)
        assertTrue(layoutRects(emptyList(), 100f, 100f).isEmpty())
    }

    @Test
    fun brightnessIsIndependentOfCursorAndRejectsRemovedTargets() {
        val link = LoopbackMockTransport()
        val vm = connectedViewModel(link)
        link.simulateServerMessage(three.copy(displays = listOf(left.copy(brightness = 0), main, tv)))
        runPending()
        link.clearSentMessages()
        vm.setBrightness(tv.id, 50)
        vm.setBrightness(left.id, -1)
        vm.setBrightness(left.id, 100)
        link.simulateServerMessage(three.copy(displays = listOf(main, tv)))
        runPending()
        vm.setBrightness(left.id, 60)
        assertEquals(listOf(com.pcremote.client.protocol.SetBrightnessMessage(left.id, 100)), link.getSentMessages())
        assertTrue(vm.uiState.value.displays.displays.single { it.cursor }.id == main.id)
    }
}
