package com.pcremote.client

import com.pcremote.client.protocol.*
import com.pcremote.client.protocol.SetDisplayConfigMessage
import com.pcremote.client.protocol.DisplayProfileDeleteMessage
import com.pcremote.client.protocol.DisplayProfileSaveMessage
import com.pcremote.client.protocol.DisplaySetupGetMessage
import com.pcremote.client.protocol.normalizedClipboardText
import com.pcremote.client.protocol.ClipboardSetMessage
import com.pcremote.client.protocol.ClipboardResultMessage

import com.pcremote.client.protocol.AnnounceReply
import com.pcremote.client.protocol.AuthMessage
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ConfigMessage
import com.pcremote.client.protocol.DiscoverProbe
import com.pcremote.client.protocol.DiscoveryMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusIntent
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.PingMessage
import com.pcremote.client.protocol.PongMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.TextMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test
    fun sliderCommandsRoundTrip() {
        for ((wire, command) in listOf(
            """{"type":"set_brightness","id":"desk","brightness":0}""" to
                com.pcremote.client.protocol.SetBrightnessMessage("desk", 0),
            """{"type":"set_app_volume","session":"chrome.exe","app_volume":100}""" to
                com.pcremote.client.protocol.SetAppVolumeMessage("chrome.exe", 100),
        )) {
            assertEquals(command, ProtocolJson.decodeFromString(ClientMessage.serializer(), wire))
            assertEquals(wire, ProtocolJson.encodeToString(ClientMessage.serializer(), command))
        }
    }

    @Test
    fun clipboardTextLimitsAndWire() {
        val max = "🎬".repeat(4096)
        assertEquals(max, normalizedClipboardText(max))
        for (invalid in listOf("", max + "x", "\u0000", "\uD800", "\uDC00")) {
            assertEquals(null, normalizedClipboardText(invalid))
        }
        assertEquals(" \n\n ", normalizedClipboardText(" \r\n\r "))
        assertEquals(ClipboardSetMessage("r1", "árvíz 🎬"), ProtocolJson.decodeFromString(
            ClientMessage.serializer(), """{"type":"clipboard_set","request_id":"r1","text":"árvíz 🎬"}"""
        ))
        assertEquals(ClipboardResultMessage("r2", "ok", "🎬"), ProtocolJson.decodeFromString(
            ServerMessage.serializer(), """{"type":"clipboard_result","request_id":"r2","result":"ok","text":"🎬"}"""
        ))
    }


    private fun assertJsonEquals(expectedJson: String, actualJson: String) {
        val expectedElement = Json.parseToJsonElement(expectedJson)
        val actualElement = Json.parseToJsonElement(actualJson)
        assertEquals(expectedElement, actualElement)
    }

    @Test
    fun discoveryMessages_exactContractRoundTrip() {
        val discoverWire = """
            {
              "type": "discover",
              "app": "pcremote",
              "version": 1
            }
        """.trimIndent()
        val decodedProbe = ProtocolJson.decodeFromString(DiscoveryMessage.serializer(), discoverWire)
        assertEquals(DiscoverProbe(app = "pcremote", version = 1), decodedProbe)
        assertJsonEquals(
            discoverWire,
            ProtocolJson.encodeToString(DiscoveryMessage.serializer(), DiscoverProbe()),
        )

        val announceWire = """
            {
              "type": "announce",
              "app": "pcremote",
              "version": 1,
              "hostname": "LIVINGROOM-PC",
              "ws_port": 9876,
              "auth_required": true
            }
        """.trimIndent()
        val expectedAnnounce = AnnounceReply(
            app = "pcremote",
            version = 1,
            hostname = "LIVINGROOM-PC",
            wsPort = 9876,
            authRequired = true,
        )
        val decodedAnnounce = ProtocolJson.decodeFromString(DiscoveryMessage.serializer(), announceWire)
        assertEquals(expectedAnnounce, decodedAnnounce)
        assertJsonEquals(
            announceWire,
            ProtocolJson.encodeToString(DiscoveryMessage.serializer(), expectedAnnounce),
        )
    }

    @Test
    fun clientMessages_exactContractRoundTrip() {
        data class Case(val wire: String, val message: ClientMessage)

        val cases = listOf(
            Case(
                wire = """{"type":"auth","pin":"4829","client_name":"Pixel 9"}""",
                message = AuthMessage(pin = "4829", clientName = "Pixel 9"),
            ),
            Case(
                wire = """{"type":"move","dx":1.85,"dy":-0.62,"dt":8}""",
                message = MoveMessage(dx = 1.85f, dy = -0.62f, dt = 8),
            ),
            Case(
                wire = """{"type":"click","button":"left","count":1}""",
                message = ClickMessage(button = MouseButton.LEFT, count = 1),
            ),
            Case(
                wire = """{"type":"mouse_button","button":"left","action":"down"}""",
                message = MouseButtonMessage(button = MouseButton.LEFT, action = MouseAction.DOWN),
            ),
            Case(
                wire = """{"type":"scroll","dx":0.0,"dy":-0.35}""",
                message = ScrollMessage(dx = 0.0f, dy = -0.35f),
            ),
            Case(
                wire = """{"type":"text","text":"sci-fi movies 4k"}""",
                message = TextMessage(text = "sci-fi movies 4k"),
            ),
            Case(
                wire = """{"type":"key","key":"t","modifiers":["ctrl"]}""",
                message = KeyMessage(key = "t", modifiers = listOf(KeyModifier.CTRL)),
            ),
            Case(
                wire = """{"type":"media","action":"volume_up"}""",
                message = MediaMessage(action = MediaAction.VOLUME_UP),
            ),
            Case(
                wire = """{"type":"config","sensitivity":1.25}""",
                message = ConfigMessage(sensitivity = 1.25f),
            ),
            Case(
                wire = """{"type":"config","sensitivity":1.25,"keyboard_popup_mode":"manual"}""",
                message = ConfigMessage(sensitivity = 1.25f, keyboardPopupMode = KeyboardPopupMode.MANUAL),
            ),
            Case(
                wire = """{"type":"config","sensitivity":1.0,"keyboard_popup_mode":"disabled"}""",
                message = ConfigMessage(sensitivity = 1.0f, keyboardPopupMode = KeyboardPopupMode.DISABLED),
            ),
            Case(
                wire = """{"type":"ping","ts":1734601234567}""",
                message = PingMessage(ts = 1734601234567L),
            ),
        )

        for (case in cases) {
            val decoded = ProtocolJson.decodeFromString(ClientMessage.serializer(), case.wire)
            assertEquals(case.message, decoded)
            val reencoded = ProtocolJson.encodeToString(ClientMessage.serializer(), case.message)
            assertJsonEquals(case.wire, reencoded)
        }
    }

    @Test
    fun serverMessages_exactContractRoundTrip() {
        data class Case(val wire: String, val message: ServerMessage)

        val cases = listOf(
            Case(
                wire = """{"type":"hello","version":1,"hostname":"LIVINGROOM-PC","auth_required":true}""",
                message = HelloMessage(version = 1, hostname = "LIVINGROOM-PC", authRequired = true),
            ),
            Case(
                wire = """{"type":"auth_ok","session_id":"f47ac10b"}""",
                message = AuthOkMessage(sessionId = "f47ac10b"),
            ),
            Case(
                wire = """{"type":"pong","ts":1734601234567}""",
                message = PongMessage(ts = 1734601234567L),
            ),
            Case(
                wire = """{"type":"error","code":"INVALID_PAYLOAD","message":"Unsupported key identifier: 'capslock'"}""",
                message = ErrorMessage(
                    code = "INVALID_PAYLOAD",
                    message = "Unsupported key identifier: 'capslock'",
                ),
            ),
            Case(
                wire = """{"type":"focus","text_input":true}""",
                message = FocusMessage(textInput = true),
            ),
            Case(
                wire = """{"type":"focus","text_input":false}""",
                message = FocusMessage(textInput = false),
            ),
            Case(
                wire = """{"type":"focus","text_input":true,"intent":"hint"}""",
                message = FocusMessage(textInput = true, intent = FocusIntent.HINT),
            ),
        )

        for (case in cases) {
            val decoded = ProtocolJson.decodeFromString(ServerMessage.serializer(), case.wire)
            assertEquals(case.message, decoded)
            val reencoded = ProtocolJson.encodeToString(ServerMessage.serializer(), case.message)
            assertJsonEquals(case.wire, reencoded)
        }
    }

    @Test
    fun defaultFields_areEncodedExplicitly() {
        assertJsonEquals(
            """{"type":"auth","pin":"1234","client_name":""}""",
            ProtocolJson.encodeToString(ClientMessage.serializer(), AuthMessage(pin = "1234")),
        )
        assertJsonEquals(
            """{"type":"click","button":"right","count":1}""",
            ProtocolJson.encodeToString(ClientMessage.serializer(), ClickMessage(button = MouseButton.RIGHT)),
        )
        assertJsonEquals(
            """{"type":"scroll","dx":0.0,"dy":0.0}""",
            ProtocolJson.encodeToString(ClientMessage.serializer(), ScrollMessage()),
        )
        assertJsonEquals(
            """{"type":"key","key":"enter","modifiers":[]}""",
            ProtocolJson.encodeToString(ClientMessage.serializer(), KeyMessage(key = "enter")),
        )
        assertJsonEquals(
            """{"type":"announce","app":"pcremote","version":1,"hostname":"PC","ws_port":9876,"auth_required":false}""",
            ProtocolJson.encodeToString(
                DiscoveryMessage.serializer(),
                AnnounceReply(hostname = "PC", wsPort = 9876, authRequired = false),
            ),
        )
    }

    @Test
    fun ignoreUnknownKeys_allowsForwardCompatibleFields() {
        val helloWithExtra = """
            {"type":"hello","version":1,"hostname":"TV-PC","auth_required":false,"extra_feature":42}
        """.trimIndent()
        val decodedHello = ProtocolJson.decodeFromString(ServerMessage.serializer(), helloWithExtra)
        assertEquals(HelloMessage(version = 1, hostname = "TV-PC", authRequired = false), decodedHello)

        val announceWithExtra = """
            {"type":"announce","app":"pcremote","version":1,"hostname":"TV-PC","ws_port":9876,"auth_required":true,"os":"win11"}
        """.trimIndent()
        val decodedAnnounce = ProtocolJson.decodeFromString(DiscoveryMessage.serializer(), announceWithExtra)
        assertEquals(
            AnnounceReply(
                app = "pcremote",
                version = 1,
                hostname = "TV-PC",
                wsPort = 9876,
                authRequired = true,
            ),
            decodedAnnounce,
        )
    }

    @Test
    fun enumsAndConstants_matchWireContract() {
        val mediaJson = MediaAction.entries.map {
            Json.parseToJsonElement(
                ProtocolJson.encodeToString(ClientMessage.serializer(), MediaMessage(it)),
            ).jsonObject["action"]?.jsonPrimitive?.content
        }
        assertEquals(
            listOf("volume_up", "volume_down", "volume_mute", "play_pause", "next_track", "prev_track"),
            mediaJson,
        )

        val modifierJson = Json.parseToJsonElement(
            ProtocolJson.encodeToString(
                ClientMessage.serializer(),
                KeyMessage(key = "a", modifiers = KeyModifier.entries),
            ),
        ).jsonObject["modifiers"].toString()
        assertEquals("""["ctrl","shift","alt","win"]""", modifierJson)

        val buttonJson = MouseButton.entries.map {
            Json.parseToJsonElement(
                ProtocolJson.encodeToString(ClientMessage.serializer(), ClickMessage(button = it)),
            ).jsonObject["button"]?.jsonPrimitive?.content
        }
        assertEquals(listOf("left", "right", "middle"), buttonJson)

        val actionJson = MouseAction.entries.map {
            Json.parseToJsonElement(
                ProtocolJson.encodeToString(
                    ClientMessage.serializer(),
                    MouseButtonMessage(button = MouseButton.LEFT, action = it),
                ),
            ).jsonObject["action"]?.jsonPrimitive?.content
        }
        assertEquals(listOf("down", "up"), actionJson)

        assertEquals(9876, ProtocolConstants.DEFAULT_WS_PORT)
        assertEquals(9877, ProtocolConstants.DEFAULT_DISCOVERY_PORT)
        assertEquals(4001, ProtocolConstants.CLOSE_AUTH_FAILED)
        assertEquals(4002, ProtocolConstants.CLOSE_SESSION_REPLACED)
        assertEquals(4003, ProtocolConstants.CLOSE_TWO_PHONES)
        assertEquals(1024, ProtocolConstants.MAX_TEXT_LENGTH)
        assertTrue(ProtocolConstants.ALLOWED_KEYS.containsAll(listOf("enter", "escape", "browser_back", "f12", "plus", "minus", "a", "z", "0", "9")))
        assertEquals(67, ProtocolConstants.ALLOWED_KEYS.size)
    }

    @Test
    fun focusIntent_defaultsToOpenForOlderServers() {
        val old = ProtocolJson.decodeFromString(ServerMessage.serializer(), """{"type":"focus","text_input":true}""")
        assertEquals(FocusMessage(textInput = true, intent = FocusIntent.OPEN), old)
        val explicit = ProtocolJson.decodeFromString(
            ServerMessage.serializer(),
            """{"type":"focus","text_input":true,"intent":"open"}""",
        )
        assertEquals(old, explicit)
        // A future intent value must not break decoding (the ViewModel treats it like a hint).
        val future = ProtocolJson.decodeFromString(
            ServerMessage.serializer(),
            """{"type":"focus","text_input":true,"intent":"maybe"}""",
        ) as FocusMessage
        assertEquals("maybe", future.intent)
    }

    @Test
    fun displays_canSwitchDefaultsToAllowed() {
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json) as
            com.pcremote.client.protocol.DisplaysMessage
        assertTrue(read("""{"type":"displays","available":true,"displays":[]}""").canSwitch)
        assertFalse(read("""{"type":"displays","available":true,"displays":[],"can_switch":false}""").canSwitch)
    }

    @Test
    fun displaySetup_isSentAsTheContractSays() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        for ((message, expected) in listOf(
            DisplaySetupGetMessage("d1") to """{"type":"display_setup_get","request_id":"d1"}""",
            DisplayProfileSaveMessage("d2", "9c41", "Desktop", primary = "a-1", capture = true) to
                """{"type":"display_profile_save","request_id":"d2","revision":"9c41","name":"Desktop","primary":"a-1","capture":true}""",
            DisplayProfileSaveMessage("d3", "9c41", "Desk", id = "desktop") to
                """{"type":"display_profile_save","request_id":"d3","revision":"9c41","name":"Desk","id":"desktop"}""",
            DisplayProfileDeleteMessage("d4", "desktop") to """{"type":"display_profile_delete","request_id":"d4","id":"desktop"}""",
            SetDisplayConfigMessage("enable", "a-2", "9c41") to
                """{"type":"set_display_config","action":"enable","id":"a-2","revision":"9c41"}""",
            SetDisplayConfigMessage("profile", "desktop", "9c41", "a-1") to
                """{"type":"set_display_config","action":"profile","id":"desktop","revision":"9c41","primary":"a-1"}""",
            SetDisplayConfigMessage("extend_all") to """{"type":"set_display_config","action":"extend_all"}""",
        )) assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(json(message)))
    }

    @Test
    fun displaySetup_isReadWithAndWithoutWhatThePcKnows() {
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json)
        assertFalse((read("""{"type":"auth_ok","session_id":"s"}""") as AuthOkMessage).displaySetup)
        assertTrue((read("""{"type":"auth_ok","session_id":"s","display_setup":true}""") as AuthOkMessage).displaySetup)
        val setup = read("""{"type":"display_setup","request_id":"d1","available":true,"result":null,"revision":"9c41","targets":[
            {"id":"a-1","name":"LG","nickname":null,"state":"active","primary":true,"x":0,"y":0,"width":2560,"height":1440},
            {"id":"a-2","name":"TCL TV","nickname":"TV","state":"new_state","primary":false,"x":null,"y":null,"width":null,"height":null,"later":1}],
            "profiles":[{"id":"cinema","name":"Cinema","state":"missing","active":false,"primary":null,"displays":[],"missing":["TV"]},
            {"id":"all","name":"All displays","state":"ready","active":true,"primary":"a-1",
             "displays":[{"id":"a-1","x":0,"y":0,"width":2560,"height":1440}],"missing":["TV"]}]}""") as DisplaySetupMessage
        assertEquals(listOf("LG", "TV"), setup.targets.map { it.label })
        assertEquals(listOf(false, true), setup.profiles.map { it.ready })
        assertEquals(DisplaySetupMessage("d2", false, "unavailable"),
            read("""{"type":"display_setup","request_id":"d2","available":false,"result":"unavailable","revision":"","targets":[],"profiles":[]}"""))
    }

    @Test
    fun turns_areSentAndReadAsTheContractSays() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json)
        assertJsonEquals("""{"type":"auth","pin":"4829","client_name":"Pixel 9","share_id":"3f1c9a52-7d1e"}""",
            json(AuthMessage("4829", "Pixel 9", "3f1c9a52-7d1e")))
        assertJsonEquals("""{"type":"turn_ack","turn":7}""", json(TurnAckMessage(7)))
        assertEquals(null, (read("""{"type":"auth_ok","session_id":"s"}""") as AuthOkMessage).turns)
        assertEquals(TurnInfo("free", 7),
            (read("""{"type":"auth_ok","session_id":"s","turns":{"state":"free","turn":7}}""") as AuthOkMessage).turns)
        assertEquals(ControlMessage("busy", 8), read("""{"type":"control","state":"busy","turn":8}"""))
    }

    /** The same lines as in backend/tests/test_window_list.py. */
    @Test
    fun windowList_isSentAndReadAsTheContractSays() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json)
        assertJsonEquals("""{"type":"window_list_get","request_id":"l1"}""", json(WindowListGetMessage("l1")))
        assertJsonEquals("""{"type":"window_list_get","request_id":"l2","display_id":"1a2b3-1102"}""", json(WindowListGetMessage("l2", "1a2b3-1102")))
        assertJsonEquals("""{"type":"window_list_get","request_id":"l3","app_id":"k3f9a1"}""", json(WindowListGetMessage("l3", appId = "k3f9a1")))
        assertEquals(listOf(null, false, true), listOf("", ""","window_list":false""", ""","window_list":true""").map {
            (read("""{"type":"auth_ok","session_id":"s"$it}""") as AuthOkMessage).windowList
        })
        val list = read("""{"type":"window_list","request_id":"l1","allowed":true,"result":"ok","partial":false,"windows":[
            {"ref":"q7Zr0c9KpXw2","name":"Brave","number":1,"display_id":"1a2b3-1100","state":"maximized","front":true,
             "icon_key":"5b0c9e1f7a2d4c68","title":"Harbour timelapse","app_ids":["k3f9a1"]},
            {"ref":"Vb31mTq8sLd0","name":"Spotify","display_id":"1a2b3-1102","state":"minimized","later":1}]}""") as WindowListMessage
        assertEquals(WindowListMessage(true, listOf(
            ListedWindow("q7Zr0c9KpXw2", "Brave", "maximized", 1, "1a2b3-1100", true, "5b0c9e1f7a2d4c68", "Harbour timelapse", listOf("k3f9a1")),
            ListedWindow("Vb31mTq8sLd0", "Spotify", "minimized", displayId = "1a2b3-1102")), "l1", "ok"), list)
        assertEquals(WindowListMessage(false), read("""{"type":"window_list","allowed":false,"result":null,"partial":false,"windows":[]}"""))
        assertEquals(DeskWindow("Brave", number = 2),
            (read("""{"type":"windows_state","request_id":"w","window":{"name":"Brave","number":2}}""") as WindowsStateMessage).window)
    }

    @Test
    fun windowManagementIsAdditiveOnV1() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json)
        for (action in listOf("minimize", "maximize", "restore", "close")) {
            assertJsonEquals("""{"type":"window_action","request_id":"x","ref":"r","action":"$action"}""",
                json(WindowActionMessage("x", "r", action)))
        }
        assertJsonEquals("""{"type":"window_action","request_id":"x4","ref":"r4","action":"restore_move","display_id":"1a2b3-1102"}""",
            json(WindowActionMessage("x4", "r4", "restore_move", "1a2b3-1102")))
        assertEquals(WindowResultMessage("x5", "requested"), read("""{"type":"window_result","request_id":"x5","result":"requested"}"""))
        // M9.2 treats the action names as strings. Unknown names do not affect its two controls.
        val extended = read("""{"type":"window_list","allowed":true,"can_act":true,"windows":[
            {"ref":"r","name":"Brave","actions":["focus","move","minimize","maximize","close","future"]}]}""") as WindowListMessage
        assertEquals(listOf("focus", "move"), extended.windows.single().actions.filter { it in setOf("focus", "move") })
    }

    /** The same lines as in backend/tests/test_window_actions.py. */
    @Test
    fun windowActions_matchWire() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        fun read(json: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), json)
        assertJsonEquals("""{"type":"window_list_get","request_id":"l4","ref":"q7Zr0c9KpXw2"}""", json(WindowListGetMessage("l4", ref = "q7Zr0c9KpXw2")))
        assertJsonEquals("""{"type":"window_action","request_id":"a1","ref":"q7Zr0c9KpXw2","action":"focus"}""", json(WindowActionMessage("a1", "q7Zr0c9KpXw2", "focus")))
        assertJsonEquals("""{"type":"window_action","request_id":"a2","ref":"q7Zr0c9KpXw2","action":"move","display_id":"1a2b3-1102"}""",
            json(WindowActionMessage("a2", "q7Zr0c9KpXw2", "move", "1a2b3-1102")))
        assertJsonEquals("""{"type":"app_launch","request_id":"r1","id":"k3f9a1"}""", json(AppLaunchMessage("r1", "k3f9a1")))
        assertJsonEquals("""{"type":"app_launch","request_id":"r1","id":"k3f9a1","start":false,"display_id":"1a2b3-1102"}""",
            json(AppLaunchMessage("r1", "k3f9a1", false, "1a2b3-1102")))
        assertEquals(listOf(null, false, true), listOf("", ""","window_actions":false""", ""","window_actions":true""").map {
            (read("""{"type":"auth_ok","session_id":"s"$it}""") as AuthOkMessage).windowActions
        })
        assertEquals(WindowResultMessage("a2", "ok", ListedWindow("nEw0ref4Bcde", "Brave", number = 2, displayId = "1a2b3-1102", actions = listOf("focus", "move"))),
            read("""{"type":"window_result","request_id":"a2","result":"ok","window":{"ref":"nEw0ref4Bcde","name":"Brave","state":"normal",
                "number":2,"display_id":"1a2b3-1102","actions":["focus","move"]}}"""))
        assertEquals(WindowResultMessage("a1", "expired"), read("""{"type":"window_result","request_id":"a1","result":"expired"}"""))
        assertTrue((read("""{"type":"window_list","request_id":"l","allowed":true,"result":"ok","partial":false,"windows":[],"can_act":true}""") as WindowListMessage).canAct)
        assertEquals("ok", (read("""{"type":"app_result","request_id":"r1","id":"k3f9a1","result":"focused","placed":"ok"}""") as AppResultMessage).placed)
        val large = WindowResultMessage("a", "ok", ListedWindow("r", "N".repeat(300), title = "T".repeat(300), actions = List(80) { "focus" })).bounded()
        assertTrue((large as WindowResultMessage).window!!.let { it.name.length == 256 && it.title!!.length == 256 && it.actions.size == 8 })
    }

    @Test
    fun windowList_isBounded() {
        val many = List(70) { ListedWindow("r$it", "N".repeat(300), title = "T".repeat(300), appIds = List(80) { "a" }) }
        val list = WindowListMessage(true, many.take(1) + many, "l", "ok").bounded() as WindowListMessage
        assertEquals(64, list.windows.size)
        assertTrue(list.partial && list.windows.map { it.ref }.distinct().size == 64)
        assertTrue(list.windows.all { it.name.length == 256 && it.title!!.length == 256 && it.appIds.size == 64 })
        assertFalse((WindowListMessage(true, many.take(64), "l", "ok").bounded() as WindowListMessage).partial)
    }

    /** CONTEXT.md §6.4 item 22. */
    @Test
    fun turns_onlyWhatTouchesThePcIsAnAction() {
        for (passive in listOf(AuthMessage("1"), TurnAckMessage(1), PingMessage(1), ConfigMessage(1f), CursorWatchMessage(true),
            GetDisplaysMessage, DisplaySetupGetMessage("r"), TimerGetMessage("r"), AppsGetMessage("r"), WindowsGetMessage("r"),
            WindowListGetMessage("r"), WindowListGetMessage("r", ref = "w"), IconGetMessage("r", "k"), ConfirmDisplayChangeMessage(true), MouseButtonMessage(MouseButton.LEFT, MouseAction.UP),
            MediaSessionMessage(MediaSessionAction.QUERY), MediaSessionMessage(MediaSessionAction.LIST_TABS))) {
            assertFalse("$passive", passive.isAction)
        }
        for (action in listOf(MoveMessage(1f, 0f, 8), ClickMessage(MouseButton.LEFT), ScrollMessage(0f, 1f), TextMessage("a"), KeyMessage("a"),
            MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN), MediaMessage(MediaAction.VOLUME_UP),
            MediaSessionMessage(MediaSessionAction.PLAY_PAUSE), FocusDisplayMessage("d"), SetDisplayConfigMessage("extend_all"),
            DisplayProfileSaveMessage("r", "v", "Desk"), DisplayProfileDeleteMessage("r", "desk"), RenameDisplayMessage("d", "TV"),
            SetBrightnessMessage("d", 50), SetAppVolumeMessage("d", 50), PowerMessage(PowerAction.LOCK), TimerSetMessage("r", TimerAction.SLEEP, 1800),
            TimerCancelMessage("r", "t", 1), AppLaunchMessage("r", "a"), WindowMoveMessage("r", "d"), WindowActionMessage("r", "w", "focus"), ClipboardSetMessage("r", "a"),
            ClipboardGetMessage("r"))) {
            assertTrue("$action", action.isAction)
        }
    }
}
