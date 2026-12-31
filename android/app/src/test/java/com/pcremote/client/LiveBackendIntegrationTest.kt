package com.pcremote.client

import kotlinx.coroutines.coroutineScope
import javax.net.SocketFactory
import java.net.Socket
import java.net.InetSocketAddress
import com.pcremote.client.data.transport.VpnLink
import com.pcremote.client.data.transport.RouteProblem
import com.pcremote.client.data.transport.RemoteTarget
import com.pcremote.client.data.UdpDiscoveryClient
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.protocol.DisplayProfileDeleteMessage
import com.pcremote.client.protocol.DisplayProfileSaveMessage
import com.pcremote.client.protocol.DisplaySetupMessage
import com.pcremote.client.protocol.DisplaySetupGetMessage
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ClipboardGetMessage
import com.pcremote.client.protocol.ClipboardSetMessage
import com.pcremote.client.protocol.ClipboardResultMessage
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ConfigMessage
import com.pcremote.client.protocol.ConfirmDisplayChangeMessage
import com.pcremote.client.protocol.DisplayChangePendingMessage
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.FocusDisplayMessage
import com.pcremote.client.protocol.GetDisplaysMessage
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.LockStateMessage
import com.pcremote.client.protocol.MediaTabsMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.PowerMessage
import com.pcremote.client.protocol.PowerResultMessage
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.PingMessage
import com.pcremote.client.protocol.PongMessage
import com.pcremote.client.protocol.RenameDisplayMessage
import com.pcremote.client.protocol.SetAppVolumeMessage
import com.pcremote.client.protocol.SetBrightnessMessage
import com.pcremote.client.protocol.SetDisplayConfigMessage
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.protocol.TextMessage
import com.pcremote.client.protocol.AppLaunchMessage
import com.pcremote.client.protocol.AppResultMessage
import com.pcremote.client.protocol.AppsGetMessage
import com.pcremote.client.protocol.AppsStateMessage
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.TimerCancelMessage
import com.pcremote.client.protocol.TimerGetMessage
import com.pcremote.client.protocol.TimerSetMessage
import com.pcremote.client.protocol.TimerStateMessage
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.CursorWatchMessage
import com.pcremote.client.protocol.IconGetMessage
import com.pcremote.client.protocol.IconMessage
import com.pcremote.client.protocol.WindowMoveMessage
import com.pcremote.client.protocol.ListedWindow
import com.pcremote.client.protocol.WindowActionMessage
import com.pcremote.client.protocol.WindowResultMessage
import com.pcremote.client.protocol.WindowListGetMessage
import com.pcremote.client.protocol.WindowListMessage
import com.pcremote.client.protocol.WindowsGetMessage
import com.pcremote.client.protocol.WindowsStateMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import kotlin.reflect.KClass

class LiveBackendIntegrationTest {

    @Test
    fun liveDiscoveryAndWebSocketSession_roundTripsAllCommandsAgainstDryRunBackend() = runBlocking {
        assumeTrue(
            "Live integration disabled (pass -Dpcremote.liveIntegration=true to enable)",
            System.getProperty("pcremote.liveIntegration") == "true",
        )

        val hostIp = System.getProperty("pcremote.testHost") ?: "127.0.0.1"
        val wsPort = (System.getProperty("pcremote.testPort") ?: "9876").toInt()
        val discoveryPort = (System.getProperty("pcremote.discoveryPort") ?: "9877").toInt()
        val pin = System.getProperty("pcremote.testPin")?.takeIf { it.isNotBlank() }

        // 1. UDP Discovery against live backend
        val discovery = UdpDiscoveryClient(
            discoveryPort = discoveryPort,
            broadcastAddressProvider = { listOf(InetAddress.getByName(hostIp)) },
        )
        val hosts = discovery.discover(timeoutMs = 2000L)
        assertTrue("Expected at least one discovered host on $hostIp:$discoveryPort", hosts.isNotEmpty())
        val target = hosts.first { it.port == wsPort }
        assertTrue(target.hostname.isNotBlank())

        // 2. OkHttpWebSocketTransport full lifecycle + all ClientMessage commands
        val transportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = OkHttpWebSocketTransport(
            scope = transportScope,
            clientName = "LiveIntegrationTest",
        )

        try {
            transport.connect(hostIp, target.port, pin)
            val connected = withTimeout(5_000L) {
                transport.connectionState.first {
                    it is ConnectionState.Connected || it is ConnectionState.PinRequired
                }
            }
            assertTrue("Expected Connected state, got $connected", connected is ConnectionState.Connected)

            assertTrue(transport.send(ConfigMessage(sensitivity = 1.25f, keyboardPopupMode = KeyboardPopupMode.SMART)))
            assertTrue(transport.send(MoveMessage(dx = 2.0f, dy = -1.5f, dt = 8)))
            assertTrue(transport.send(ClickMessage(button = MouseButton.LEFT, count = 1)))
            assertTrue(transport.send(ScrollMessage(dx = 0f, dy = -0.5f)))
            assertTrue(transport.send(TextMessage(text = "hello from live test")))
            assertTrue(transport.send(KeyMessage(key = "t", modifiers = listOf(KeyModifier.CTRL))))
            assertTrue(transport.send(MediaMessage(action = MediaAction.VOLUME_UP)))

            assertEquals(pin != null, (connected as ConnectionState.Connected).clipboardText)
            assertTrue(transport.send(KeyMessage("f"), connected.sessionId))
            assertTrue(transport.send(KeyMessage("escape"), connected.sessionId))
            suspend fun transfer(message: ClientMessage): ClipboardResultMessage {
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(4000) { transport.incomingMessages.filterIsInstance<ClipboardResultMessage>().first() }
                }
                assertTrue(transport.send(message, connected.sessionId))
                return reply.await()
            }
            if (pin != null) {
                assertEquals(ClipboardResultMessage("r1", "ok"), transfer(ClipboardSetMessage("r1", "árvíz 🎬")))
                assertEquals(ClipboardResultMessage("r2", "ok", "árvíz 🎬"), transfer(ClipboardGetMessage("r2")))
            } else {
                assertEquals(ClipboardResultMessage("r1", "disabled"), transfer(ClipboardSetMessage("r1", "test")))
                assertEquals(ClipboardResultMessage("r2", "disabled"), transfer(ClipboardGetMessage("r2")))
            }
            for (key in listOf("c", "v", "x", "z")) {
                assertTrue(transport.send(KeyMessage(key, listOf(KeyModifier.CTRL))))
            }
            assertTrue(transport.send(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)))
            repeat(3) { assertTrue(transport.send(MoveMessage(1f, 0f, 10))) }
            assertTrue(transport.send(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)))

            val pingTs = System.currentTimeMillis()
            val pongDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) {
                    transport.incomingMessages
                        .filterIsInstance<PongMessage>()
                        .first { it.ts == pingTs }
                }
            }
            assertTrue(transport.send(PingMessage(ts = pingTs)))
            val pong = pongDeferred.await()
            assertEquals(pingTs, pong.ts)

            // Media sessions: the --dry-run backend serves one demo "video" session.
            val stateDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) {
                    transport.incomingMessages.filterIsInstance<MediaStateMessage>().first()
                }
            }
            assertTrue(transport.send(MediaSessionMessage(MediaSessionAction.QUERY)))
            val state = stateDeferred.await()
            assertTrue("media control should be available in --dry-run", state.available)
            val demo = state.sessions.first { it.id == state.target }
            assertTrue(demo.appVolume != null)
            assertTrue(transport.send(SetAppVolumeMessage(demo.id, 23)))
            val seekDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) {
                    transport.incomingMessages.filterIsInstance<MediaStateMessage>().first { it.result != null }
                }
            }
            assertTrue(transport.send(MediaSessionMessage(MediaSessionAction.SEEK, session = demo.id, offset = 15f)))
            val seeked = seekDeferred.await()
            assertEquals("ok", seeked.result)
            assertEquals(23, seeked.sessions.first { it.id == demo.id }.appVolume)
            val after = seeked.sessions.first { it.id == demo.id }
            assertTrue(
                "position should jump about +15 s (${demo.position} -> ${after.position})",
                after.position!! - demo.position!! in 14.0..20.0,
            )

            // Displays: the --dry-run backend serves a fixed 3-display desk (2 monitors + "TCL TV").
            val listDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<DisplaysMessage>().first() }
            }
            assertTrue(transport.send(GetDisplaysMessage))
            val list = listDeferred.await()
            assertTrue("display control should be available in --dry-run", list.available)
            assertEquals(3, list.displays.size)
            val tv = list.displays.first { it.name == "TCL TV" }
            assertEquals(null, tv.brightness)
            val monitor = list.displays.first { it.brightness != null }
            val changed = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<DisplaysMessage>().first() }
            }
            assertTrue(transport.send(SetBrightnessMessage(monitor.id, 72)))
            assertEquals(72, changed.await().displays.first { it.id == monitor.id }.brightness)
            val lockDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) {
                    transport.incomingMessages.filterIsInstance<DisplaysMessage>().first { it.result != null }
                }
            }
            assertTrue(transport.send(FocusDisplayMessage(tv.id, lock = true, jump = true)))
            val locked = lockDeferred.await()
            assertEquals("ok", locked.result)
            assertEquals(tv.id, locked.locked)
            assertTrue(locked.displays.first { it.id == tv.id }.cursor)

            suspend fun displayReply(command: ClientMessage): DisplaysMessage {
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<DisplaysMessage>().first() }
                }
                assertTrue(transport.send(command))
                return reply.await()
            }

            assertTrue(demo.canJump)
            val jumped = displayReply(MediaSessionMessage(MediaSessionAction.JUMP, session = demo.id))
            assertEquals(tv.id, jumped.locked)
            assertTrue(jumped.displays.single { it.id == tv.id }.cursor)

            suspend fun mediaReply(command: ClientMessage): MediaStateMessage {
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<MediaStateMessage>().first() }
                }
                assertTrue(transport.send(command))
                return reply.await()
            }

            // A row's fullscreen button: the jump is followed by the fullscreen result. The demo player
            // has no window, so the PC says that there is nothing to make fullscreen.
            val filled = mediaReply(MediaSessionMessage(MediaSessionAction.JUMP, session = demo.id,
                fullscreen = true))
            assertEquals("fullscreen_unavailable", filled.result)

            // The player's own mute keeps its level. It has no reply: the next query reports it.
            for (mute in listOf(true, false)) {
                assertTrue(transport.send(SetAppVolumeMessage(demo.id, 23, muted = mute)))
                delay(300)
                val player = mediaReply(MediaSessionMessage(MediaSessionAction.QUERY)).sessions.first { it.id == demo.id }
                assertEquals(mute, player.appMuted == true)
                assertEquals(23, player.appVolume)
            }

            // Browser tabs with sound: listed, then one in the background shown and made fullscreen.
            assertTrue(state.canListTabs)
            val tabsDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<MediaTabsMessage>().first() }
            }
            assertTrue(transport.send(MediaSessionMessage(MediaSessionAction.LIST_TABS)))
            val tabs = tabsDeferred.await()
            assertTrue(tabs.available && tabs.complete)
            assertEquals(3, tabs.tabs.size)
            val background = tabs.tabs.first { !it.selected }
            val fullscreen = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<MediaStateMessage>().first() }
            }
            val shown = displayReply(MediaSessionMessage(MediaSessionAction.JUMP_TAB, tab = background.id,
                fullscreen = true))
            assertEquals("tab_activated", shown.jumpDetail)
            assertEquals(background.displayId, shown.displays.single { it.cursor }.id)
            assertEquals("fullscreen_ok", fullscreen.await().result)
            assertTrue(tv.canRename)
            val renamed = displayReply(RenameDisplayMessage(tv.id, "Living room"))
            assertEquals("ok", renamed.result)
            val namedTv = renamed.displays.single { it.id == tv.id }
            assertEquals("Living room", namedTv.nickname)
            assertEquals(tv.name, namedTv.name)
            assertEquals(tv.id, renamed.locked)

            val reset = displayReply(RenameDisplayMessage(tv.id, null))
            assertEquals("ok", reset.result)
            val resetTv = reset.displays.single { it.id == tv.id }
            assertNull(resetTv.nickname)
            assertEquals(tv.name, resetTv.label)

            // The window in front, moved to the TV and back; its icon; and where the cursor is.
            assertTrue(connected.windows && connected.cursor)
            suspend fun <T : ServerMessage> askFor(type: KClass<T>, command: ClientMessage): T {
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { transport.incomingMessages.filterIsInstance(type).first() }
                }
                assertTrue(transport.send(command))
                return reply.await()
            }
            val front = askFor(WindowsStateMessage::class, WindowsGetMessage("w1"))
            assertEquals("Brave", front.window?.name)
            val icon = askFor(IconMessage::class, IconGetMessage("w2", front.window!!.iconKey!!))
            assertTrue(java.util.Base64.getDecoder().decode(icon.png).decodeToString(1, 4) == "PNG")
            assertNull(askFor(IconMessage::class, IconGetMessage("w3", "0123abcd")).png)
            val away = askFor(WindowsStateMessage::class, WindowMoveMessage("w4", tv.id))
            assertEquals("ok" to tv.id, away.result to away.window?.displayId)
            assertEquals("not_found", askFor(WindowsStateMessage::class, WindowMoveMessage("w5", "nowhere")).result)
            val home = askFor(WindowsStateMessage::class, WindowMoveMessage("w6", front.window!!.displayId!!, tv.id))
            assertEquals("ok" to front.window, home.result to home.window)

            // All open windows: only with a PIN and the PC's switch. Looking changes nothing.
            val open = askFor(WindowListMessage::class, WindowListGetMessage("l1"))
            assertEquals("l1", open.requestId)
            assertEquals(connected.windowList, open.allowed)
            if (open.allowed) {
                assertEquals("ok" to false, open.result to open.partial)
                val twins = open.windows.filter { it.name == "Brave" }
                assertEquals("two windows of one program are told apart", twins.size, twins.map { it.number }.distinct().size)
                assertTrue(twins.size > 1 && open.windows.map { it.ref }.distinct().size == open.windows.size)
                val first = open.windows.single { it.front }
                val now = askFor(WindowsStateMessage::class, WindowsGetMessage("l2")).window!!
                assertEquals(listOf(now.name, now.number, now.displayId), listOf(first.name, first.number, first.displayId))
                assertEquals(open.windows.filter { it.displayId == tv.id }.map { it.name to it.number },
                    askFor(WindowListMessage::class, WindowListGetMessage("l3", tv.id)).windows.map { it.name to it.number })
                assertEquals("not_found", askFor(WindowListMessage::class, WindowListGetMessage("l4", "nowhere")).result)
                for (key in open.windows.mapNotNull { it.iconKey }.distinct()) assertNotNull(askFor(IconMessage::class, IconGetMessage("i$key", key)).png)
            } else {
                assertEquals("disabled" to emptyList<ListedWindow>(), open.result to open.windows)
            }
            windowActions(transport, connected, tv.id)
            val place = askFor(CursorMessage::class, CursorWatchMessage(true))
            val pushed = askFor(CursorMessage::class, MoveMessage(200f, 0f, 16))
            assertTrue("$place -> $pushed", pushed.x != place.x)
            assertTrue(transport.send(CursorWatchMessage(false)))

            // Display setup: tried, undone; tried, kept; and the whole desk back. Nothing real changes.
            for ((action, keep, left) in listOf(
                Triple("only", false, 3), Triple("disable", true, 2), Triple("extend_all", true, 3),
            )) {
                val asked = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<DisplayChangePendingMessage>().first() }
                }
                val trial = displayReply(SetDisplayConfigMessage(action, tv.id.takeIf { action != "extend_all" }))
                assertEquals("pending", trial.result)
                assertNull(trial.locked)
                assertEquals(15, asked.await().seconds)
                asked.await().remainingMs?.let { assertTrue("$it ms left", it in 10_000..15_000) }
                val outcome = displayReply(ConfirmDisplayChangeMessage(keep))
                assertEquals(if (keep) "confirmed" else "reverted", outcome.result)
                assertNull(outcome.changeDetail)
                assertEquals(left, outcome.displays.size)
            }
            // Display profiles: saved, tried, undone, kept with another primary display, and deleted again.
            assertTrue(connected.displaySetup)
            suspend fun setupReply(id: String, command: ClientMessage): DisplaySetupMessage {
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) {
                        transport.incomingMessages.filterIsInstance<DisplaySetupMessage>().first { it.requestId == id }
                    }
                }
                assertTrue(transport.send(command))
                return reply.await()
            }
            suspend fun tried(action: String, id: String, setup: DisplaySetupMessage, keep: Boolean, primary: String? = null): DisplaysMessage {
                val trial = displayReply(SetDisplayConfigMessage(action, id, setup.revision, primary))
                assertEquals("pending", trial.result)
                val outcome = displayReply(ConfirmDisplayChangeMessage(keep))
                assertEquals(if (keep) "confirmed" else "reverted", outcome.result)
                return if (keep) trial else outcome
            }
            val whole = setupReply("p1", DisplaySetupGetMessage("p1"))
            assertTrue(whole.available && whole.result == null)
            assertEquals(3, whole.targets.count { it.state == "active" })
            assertEquals(listOf("all"), whole.profiles.filter { it.active }.map { it.id })
            assertEquals(2, tried("disable", tv.id, whole, keep = true).displays.size)
            assertEquals("stale", displayReply(SetDisplayConfigMessage("profile", "all", whole.revision)).result)
            val without = setupReply("p2", DisplaySetupGetMessage("p2"))
            assertEquals("available", without.targets.single { it.id == tv.id }.state)
            val saved = setupReply("p3", DisplayProfileSaveMessage("p3", without.revision, "Live test", capture = true))
            assertEquals("ok", saved.result)
            val profile = saved.profiles.single { it.name == "Live test" }
            assertTrue(profile.active && profile.ready && profile.displays.none { it.id == tv.id })
            assertEquals("name_taken",
                setupReply("p4", DisplayProfileSaveMessage("p4", saved.revision, "live TEST", capture = true)).result)
            assertEquals(3, tried("enable", tv.id, saved, keep = true).displays.size)
            val again = setupReply("p5", DisplaySetupGetMessage("p5"))
            assertEquals(3, tried("profile", profile.id, again, keep = false).displays.size)
            val other = profile.displays.first { it.id != profile.primary }.id
            val moved = tried("profile", profile.id, setupReply("p6", DisplaySetupGetMessage("p6")), keep = true, primary = other)
            assertEquals(other, moved.displays.single { it.primary }.id)
            val kept = setupReply("p7", DisplaySetupGetMessage("p7"))
            assertEquals(other, kept.profiles.single { it.id == profile.id }.primary)
            assertEquals("ok", setupReply("p8", DisplayProfileDeleteMessage("p8", profile.id)).result)
            assertEquals(3, tried("profile", "all", setupReply("p9", DisplaySetupGetMessage("p9")), keep = true).displays.size)

            // Sleep timer: needs a PIN and "timer_enabled": true in the server's config.
            suspend fun timerReply(id: String, command: ClientMessage): TimerStateMessage {
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) {
                        transport.incomingMessages.filterIsInstance<TimerStateMessage>().first { it.requestId == id }
                    }
                }
                assertTrue(transport.send(command))
                return reply.await()
            }
            if (pin == null) {
                assertEquals(emptyList<TimerAction>(), connected.timer)
                assertEquals("disabled", timerReply("t1", TimerSetMessage("t1", TimerAction.SLEEP, 60)).result)
            } else {
                assertEquals(TimerAction.entries, connected.timer)
                val set = timerReply("t1", TimerSetMessage("t1", TimerAction.SLEEP, 1800))
                assertEquals("ok", set.result)
                val running = set.timer!!
                assertTrue("${running.remainingMs} ms left", running.remainingMs in 1_790_000L..1_800_000L)
                val refused = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<PowerResultMessage>().first() }
                }
                assertTrue(transport.send(PowerMessage(PowerAction.SLEEP)))
                assertEquals(PowerResultMessage("sleep", "timer_active"), refused.await())
                val replaced = timerReply("t2", TimerSetMessage("t2", TimerAction.HIBERNATE, 86_400, running.id, running.revision))
                assertEquals("ok", replaced.result)
                assertEquals("hibernate", replaced.timer!!.action)
                assertEquals("stale", timerReply("t3", TimerCancelMessage("t3", running.id, running.revision)).result)
                assertEquals(replaced.timer!!.revision, timerReply("t4", TimerGetMessage("t4")).timer!!.revision)
                val ended = timerReply("t5", TimerCancelMessage("t5", replaced.timer!!.id, replaced.timer!!.revision))
                assertEquals("ok" to "canceled", ended.result to ended.last!!.result)
                assertNull(ended.timer)
                // The whole way to the action, which the dry run only notes.
                val done = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(20_000L) {
                        transport.incomingMessages.filterIsInstance<TimerStateMessage>().first { it.last?.result != "canceled" && it.timer == null }
                    }
                }
                assertEquals("ok", timerReply("t6", TimerSetMessage("t6", TimerAction.SLEEP, 1)).result)
                assertEquals("sleep", done.await().last!!.action)
            }
            approvedApps(transport, connected, pin, tv.id)
            // Power menu: the dry run only notes the command, and says that the PC is locked.
            assertEquals(PowerAction.entries, connected.power)
            val lockState = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<LockStateMessage>().first() }
            }
            for (action in listOf(PowerAction.LOCK, PowerAction.RESTART)) {
                val result = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<PowerResultMessage>().first() }
                }
                assertTrue(transport.send(PowerMessage(action)))
                assertEquals(PowerResultMessage(action.name.lowercase(), "ok"), result.await())
            }
            assertTrue(lockState.await().locked)

            transport.disconnect()
            val disconnected = withTimeout(3_000L) {
                transport.connectionState.first { it is ConnectionState.Disconnected }
            }
            assertEquals(ConnectionState.Disconnected, disconnected)
        } finally {
            transport.disconnect()
            transportScope.cancel()
        }
    }

    /** Approved apps: need a PIN, "launcher_enabled": true and one approved app. The dry run starts nothing. */
    private suspend fun approvedApps(transport: OkHttpWebSocketTransport, connected: ConnectionState.Connected, pin: String?, tv: String) = coroutineScope {
        suspend fun appsReply(id: String): AppsStateMessage {
            val reply = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<AppsStateMessage>().first { it.requestId == id } }
            }
            assertTrue(transport.send(AppsGetMessage(id)))
            return reply.await()
        }
        suspend fun launchReply(id: String, app: String, start: Boolean = true, display: String? = null): String {
            val reply = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(15_000L) { transport.incomingMessages.filterIsInstance<AppResultMessage>().first { it.requestId == id } }
            }
            assertTrue(transport.send(AppLaunchMessage(id, app, start, display)))
            return reply.await().also {
                assertEquals(app, it.id)
                if (display != null) assertEquals("ok".takeIf { connected.windowActions == true } ?: "disabled", it.placed)
            }.result
        }
        val offered = appsReply("a1")
        assertEquals(pin != null, connected.apps)
        assertEquals(pin != null, offered.allowed)
        if (pin == null) {
            assertTrue(offered.apps.isEmpty())
            assertEquals("disabled", launchReply("a2", "anything"))
        } else {
            val app = offered.apps.first()
            assertEquals(false, app.running)
            assertEquals("closed", launchReply("a0", app.id, start = false))
            assertEquals("opened", launchReply("a2", app.id))
            assertEquals("focused", launchReply("a6", app.id, start = false, display = tv))
            assertEquals(true, appsReply("a3").apps.first().running)
            assertEquals("focused", launchReply("a4", app.id))
            assertEquals("opened", launchReply("a2", app.id)) // the same request is not done again
            assertEquals("stale", launchReply("a5", "removed"))
        }
    }

    /** One of the listed windows, by its ref: moved without focus, brought forward, and never a second time by the same ref. */
    private suspend fun windowActions(transport: OkHttpWebSocketTransport, connected: ConnectionState.Connected, tv: String) = coroutineScope {
        suspend fun <T : ServerMessage> askFor(type: KClass<T>, command: ClientMessage): T {
            val reply = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance(type).first() }
            }
            assertTrue(transport.send(command))
            return reply.await()
        }
        val open = askFor(WindowListMessage::class, WindowListGetMessage("b0"))
        assertEquals(connected.windowActions, open.canAct)
        if (open.canAct) {
            val second = askFor(WindowListMessage::class, WindowListGetMessage("b1")).windows.first { it.name == "Brave" && !it.front && "move" in it.actions }
            val looked = askFor(WindowListMessage::class, WindowListGetMessage("b2", ref = second.ref)).windows.single()
            val moved = askFor(WindowResultMessage::class, WindowActionMessage("b3", looked.ref, "move", tv))
            assertEquals(Triple("ok", tv, false), Triple(moved.result, moved.window!!.displayId, moved.window!!.front))
            assertEquals(second.number, moved.window!!.number)
            assertEquals("expired", askFor(WindowResultMessage::class, WindowActionMessage("b4", looked.ref, "focus")).result)
            val shown = askFor(WindowResultMessage::class, WindowActionMessage("b5", moved.window!!.ref, "focus"))
            assertEquals("ok" to true, shown.result to shown.window!!.front)
            assertEquals(shown, askFor(WindowResultMessage::class, WindowActionMessage("b5", moved.window!!.ref, "focus")))
            val back = askFor(WindowResultMessage::class, WindowActionMessage("b6", shown.window!!.ref, "move", second.displayId))
            assertEquals("ok" to second.displayId, back.result to back.window!!.displayId)
            // Only the isolated --dry-run fixture. Never close a real program during a test.
            if (System.getProperty("pcremote.liveWindowManagement") == "true") {
                assertEquals("mock-tv", tv)
                assertEquals("mock-main", second.displayId)
                var row = back.window!!
                suspend fun change(id: String, action: String, expected: String, destination: String? = null) {
                    assertTrue(action in row.actions)
                    val reply = askFor(WindowResultMessage::class, WindowActionMessage(id, row.ref, action, destination))
                    assertEquals("ok", reply.result)
                    row = reply.window!!
                    assertEquals(second.number, row.number)
                    assertEquals(expected, row.state)
                }
                change("c1", "maximize", "maximized")
                change("c2", "minimize", "minimized")
                change("c3", "restore_move", "maximized", tv)
                assertEquals(tv, row.displayId)
                change("c4", "restore", "normal")
                assertTrue("close" in row.actions)
                assertEquals("gone", askFor(WindowResultMessage::class, WindowActionMessage("c5", row.ref, "close")).result)
                assertTrue(askFor(WindowListMessage::class, WindowListGetMessage("c6", ref = row.ref)).windows.isEmpty())
            }
        } else {
            assertEquals("disabled", askFor(WindowResultMessage::class, WindowActionMessage("b3", "anything", "focus")).result)
        }
    }

    /**
     * The remote route against a real PC server that allows only the phone address given here. Needs addresses
     * of 100.64.0.0/10 on this machine: use a throwaway network namespace, never a real network.
     */
    @Test
    fun liveRemoteRoute_allowsOnlyTheApprovedPhoneAndItsFeatures() = runBlocking {
        val host = System.getProperty("pcremote.remoteHost")
        assumeTrue("Live remote route disabled (pass -Dpcremote.remoteHost, remotePhone and testPin)", host != null)
        val phone = System.getProperty("pcremote.remotePhone")!!
        val pin = System.getProperty("pcremote.testPin")!!
        var own = phone
        val link = object : VpnLink {
            override val socketFactory = object : SocketFactory() {
                override fun createSocket() = Socket().apply { bind(InetSocketAddress(own, 0)) }
                override fun createSocket(host: String?, port: Int) = error("unused")
                override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) = error("unused")
                override fun createSocket(host: InetAddress?, port: Int) = error("unused")
                override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int) = error("unused")
            }
            override fun reaches(ip: String) = true
            override fun resolve(name: String) = listOf(InetAddress.getByName(host))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = OkHttpWebSocketTransport(scope, clientName = "LiveRemoteTest", vpn = { link })
        suspend fun settled() = withTimeout(5_000L) {
            transport.connectionState.first {
                it is ConnectionState.Connected || it is ConnectionState.PinRequired || it is ConnectionState.RouteFailed
            }
        }
        suspend fun displays(message: ClientMessage): DisplaysMessage = coroutineScope {
            val reply = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000L) { transport.incomingMessages.filterIsInstance<DisplaysMessage>().first() }
            }
            assertTrue(transport.send(message))
            reply.await()
        }
        try {
            transport.connect("tv-pc.example.ts.net", 9876, null, RemoteTarget())
            assertEquals(host, (settled() as ConnectionState.PinRequired).remoteIp)
            transport.submitPin(pin)
            val connected = withTimeout(5_000L) {
                transport.connectionState.filterIsInstance<ConnectionState.Connected>().first()
            }
            assertEquals(host, connected.remoteIp)
            assertEquals(false, connected.clipboardText)
            assertTrue(transport.send(MoveMessage(2f, 1f, 8)))
            val list = displays(GetDisplaysMessage)
            assertEquals(false, list.canSwitch)
            assertTrue(list.displays.none { it.canRename })
            assertEquals("not_allowed", displays(SetDisplayConfigMessage("extend_all")).result)
            assertEquals(false, connected.displaySetup) // profiles are for home only
            assertTrue(transport.connectionState.value is ConnectionState.Connected)

            transport.disconnect()
            own = System.getProperty("pcremote.remoteStranger")!!
            transport.connect(host, 9876, pin, RemoteTarget(host))
            assertEquals(ConnectionState.RouteFailed(RouteProblem.REFUSED), settled())
        } finally {
            transport.disconnect()
            scope.cancel()
        }
    }
}
