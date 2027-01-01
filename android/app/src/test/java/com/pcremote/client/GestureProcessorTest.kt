package com.pcremote.client

import com.pcremote.client.data.GesturePreferences
import com.pcremote.client.data.ThreeTap
import com.pcremote.client.data.ThreeSwipe
import com.pcremote.client.data.TwoTap
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.ui.touchpad.GestureEvent
import com.pcremote.client.ui.touchpad.GestureProcessor
import com.pcremote.client.ui.touchpad.HapticCue
import com.pcremote.client.ui.touchpad.TouchPointer
import com.pcremote.client.ui.touchpad.TouchSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureProcessorTest {

    private fun sample(uptimeMs: Long, vararg pointers: TouchPointer): TouchSample =
        TouchSample(uptimeMs = uptimeMs, pointers = pointers.toList())

    private fun ptr(id: Long, x: Float, y: Float, pressed: Boolean = true): TouchPointer =
        TouchPointer(id = id, xPx = x, yPx = y, pressed = pressed)

    @Test
    fun staggeredChordCommitsOnceAndSuppressesLowerFingerActions() {
        val prefs = GesturePreferences(TwoTap.MIDDLE, ThreeTap.KEYBOARD, ThreeSwipe.SEEK)
        val processor = GestureProcessor(254f, 254f, gestures = prefs)
        fun chord(dx: Float) = listOf(
            sample(0, ptr(1, 0f, 0f)),
            sample(15, ptr(1, 0f, 0f), ptr(2, 0f, 0f)),
            sample(30, ptr(1, 0f, 0f), ptr(2, 0f, 0f), ptr(3, 0f, 0f)),
            sample(45, ptr(1, dx, 0f), ptr(2, dx, 0f), ptr(3, dx, 0f)),
            sample(60, ptr(2, dx, 0f)), sample(90),
        )
        assertEquals(listOf(GestureEvent.Keyboard), processor.processFrame(chord(12f)))
        assertTrue(processor.processFrame(chord(60f)).isEmpty())
        assertEquals(listOf(GestureEvent.Seek(-15f)), processor.processFrame(chord(-100f)))
        assertEquals(listOf(GestureEvent.Seek(15f)), processor.processFrame(chord(100f)))
        processor.processFrame(chord(0f).take(3))
        processor.onCancel()
        assertTrue(processor.processFrame(listOf(sample(60))).isEmpty())
        assertTrue(GestureProcessor(254f, 254f).processFrame(chord(0f)).isEmpty())
        val scrolled = chord(0f).toMutableList().apply {
            add(2, sample(20, ptr(1, 0f, 80f), ptr(2, 0f, 80f)))
        }
        assertTrue(processor.processFrame(scrolled).all { it is GestureEvent.Message && it.message is ScrollMessage })
    }

    @Test
    fun twoTapPresetsRespectFinalLiftAndOff() {
        val trace = listOf(sample(0, ptr(1, 0f, 0f), ptr(2, 0f, 0f)),
            sample(30, ptr(2, 1f, 0f)), sample(50))
        fun run(choice: TwoTap) = GestureProcessor(254f, 254f,
            gestures = GesturePreferences(twoTap = choice)).processFrame(trace)
        assertEquals(listOf(ClickMessage(MouseButton.MIDDLE, 1)), messages(run(TwoTap.MIDDLE)))
        assertTrue(run(TwoTap.OFF).isEmpty())
    }

    private fun messages(events: List<GestureEvent>) =
        events.filterIsInstance<GestureEvent.Message>().map { it.message }

    private fun haptics(events: List<GestureEvent>) =
        events.filterIsInstance<GestureEvent.Haptic>().map { it.cue }

    @Test
    fun pxToMmConversion_respects320And520Dpi_andFallsBackTo160OnInvalidDpi() {
        // 320 dpi: 320 px = 25.4 mm
        val p320 = GestureProcessor(xdpi = 320f, ydpi = 320f)
        p320.processFrame(listOf(sample(0L, ptr(1L, 0f, 0f))))
        val move320 = messages(
            p320.processFrame(listOf(sample(8L, ptr(1L, 320f, 160f)))),
        ).single() as MoveMessage
        assertEquals(25.4f, move320.dx, 0.01f)
        assertEquals(12.7f, move320.dy, 0.01f)
        assertEquals(8, move320.dt)

        // 520 dpi: 520 px = 25.4 mm
        val p520 = GestureProcessor(xdpi = 520f, ydpi = 520f)
        p520.processFrame(listOf(sample(0L, ptr(1L, 0f, 0f))))
        val move520 = messages(
            p520.processFrame(listOf(sample(10L, ptr(1L, 520f, 260f)))),
        ).single() as MoveMessage
        assertEquals(25.4f, move520.dx, 0.01f)
        assertEquals(12.7f, move520.dy, 0.01f)
        assertEquals(10, move520.dt)

        // Invalid DPI (0f and NaN) falls back to 160 dpi without NaN/Infinity
        val pInvalid = GestureProcessor(xdpi = 0f, ydpi = Float.NaN)
        pInvalid.processFrame(listOf(sample(0L, ptr(1L, 0f, 0f))))
        val moveInvalid = messages(
            pInvalid.processFrame(listOf(sample(8L, ptr(1L, 160f, 80f)))),
        ).single() as MoveMessage
        assertTrue(moveInvalid.dx.isFinite() && moveInvalid.dy.isFinite())
        assertEquals(25.4f, moveInvalid.dx, 0.01f)
        assertEquals(12.7f, moveInvalid.dy, 0.01f)
    }

    @Test
    fun oneFingerTap_vsMoveSlop() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f) // 10 px == 1 mm

        // Quick tap < 180 ms and < 3.5 mm -> ClickMessage(LEFT, 1) + TAP_LIGHT
        assertTrue(processor.processFrame(listOf(sample(100L, ptr(1L, 0f, 0f)))).isEmpty())
        val tapEvents = processor.processFrame(
            listOf(sample(190L, ptr(1L, 15f, 10f, pressed = false))),
        )
        assertEquals(listOf(ClickMessage(MouseButton.LEFT, 1)), messages(tapEvents))
        assertEquals(listOf(HapticCue.TAP_LIGHT), haptics(tapEvents))

        // Exceeding 3.5 mm (35 px) transitions to ONE_FINGER_MOVE and does NOT emit click on lift
        processor.processFrame(listOf(sample(500L, ptr(2L, 0f, 0f))))
        val moveEvents = processor.processFrame(listOf(sample(510L, ptr(2L, 40f, 0f))))
        assertEquals(listOf(MoveMessage(4.0f, 0.0f, 10)), messages(moveEvents))
        val liftEvents = processor.processFrame(listOf(sample(550L, ptr(2L, 40f, 0f, pressed = false))))
        assertTrue(liftEvents.isEmpty())
    }

    @Test
    fun stationaryFramesPreserveElapsedTimeWithoutExtraMoves() {
        // After crossing slop, 2 px every 20 ms at 254 dpi is 10 mm/s.
        // Batching the unchanged samples into history must not change speed.
        fun replay(batch: Boolean): List<MoveMessage> {
            val pad = GestureProcessor(254f, 254f)
            pad.processFrame(listOf(sample(0, ptr(1, 0f, 0f)), sample(10, ptr(1, 40f, 0f))))
            return (0 until 40).map { i ->
                val t = 10L + i * 20L
                val x = 40f + 2f * i
                val still = sample(t + 10, ptr(1, x, 0f))
                val moved = sample(t + 20, ptr(1, x + 2, 0f, pressed = i != 39))
                if (!batch) assertTrue(pad.processFrame(listOf(still)).isEmpty())
                val events = pad.processFrame(if (batch) listOf(still, moved) else listOf(moved))
                messages(events).single() as MoveMessage
            }
        }
        val split = replay(false)
        assertEquals(800, split.sumOf { it.dt })
        assertEquals(replay(true), split)
    }

    @Test
    fun stationaryTimeReachesIdleResetButNeverTheNextContact() {
        for (lock in listOf(false, true)) {
            val pad = GestureProcessor(254f, 254f, dragLockEnabled = lock)
            if (lock) pad.processFrame(tap(0) + tap(100))
            pad.processFrame(listOf(sample(500, ptr(1, 0f, 0f)), sample(510, ptr(1, 40f, 0f))))
            for (t in 520L..580L step 10) {
                assertTrue(pad.processFrame(listOf(sample(t, ptr(1, 40f, 0f)))).isEmpty())
            }
            val resumed = messages(pad.processFrame(listOf(sample(590, ptr(1, 41f, 0f)))))
            assertEquals(80, (resumed.single() as MoveMessage).dt)
            pad.processFrame(listOf(sample(600, ptr(1, 41f, 0f)), sample(620, ptr(1, 41f, 0f, false))))
            pad.processFrame(listOf(sample(900, ptr(2, 0f, 0f))))
            val fresh = messages(pad.processFrame(listOf(sample(908, ptr(2, 50f, 0f)))))
            assertEquals(8, (fresh.single() as MoveMessage).dt)
        }
    }

    @Test
    fun intraFrameHistoricalSamples_coalesceIntoSingleMoveMessage() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f) // 10 px == 1 mm
        processor.processFrame(listOf(sample(0L, ptr(1L, 0f, 0f))))
        // Cross slop into ONE_FINGER_MOVE
        processor.processFrame(listOf(sample(8L, ptr(1L, 40f, 0f))))

        // Single frame with 3 historical + current samples -> 1 coalesced MoveMessage
        val frameEvents = processor.processFrame(
            listOf(
                sample(12L, ptr(1L, 50f, 10f)),
                sample(16L, ptr(1L, 65f, 20f)),
                sample(20L, ptr(1L, 80f, 30f)),
            ),
        )
        val msgs = messages(frameEvents)
        assertEquals(1, msgs.size)
        val move = msgs.single() as MoveMessage
        assertEquals(4.0f, move.dx, 0.01f)
        assertEquals(3.0f, move.dy, 0.01f)
        assertEquals(12, move.dt)
    }

    @Test
    fun twoFingerTap_includingStaggeredTouchdown_emitsRightClick() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f)

        // Staggered touchdown: finger 1 lands at t=100, finger 2 lands at t=115
        assertTrue(processor.processFrame(listOf(sample(100L, ptr(1L, 100f, 100f)))).isEmpty())
        assertTrue(
            processor.processFrame(
                listOf(sample(115L, ptr(1L, 100f, 100f), ptr(2L, 200f, 100f))),
            ).isEmpty(),
        )
        // Both lift at t=210 (< 220 ms, < 4.5 mm travel)
        val events = processor.processFrame(
            listOf(
                sample(
                    210L,
                    ptr(1L, 110f, 100f, pressed = false),
                    ptr(2L, 210f, 100f, pressed = false),
                ),
            ),
        )
        assertEquals(listOf(ClickMessage(MouseButton.RIGHT, 1)), messages(events))
        assertEquals(listOf(HapticCue.TAP_MEDIUM), haptics(events))
    }

    @Test
    fun twoFingerScroll_respectsNaturalScrollSpeedAxisLockAndWireSigns() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f) // 10 px == 1 mm

        // Natural scroll = true: finger moves UP (dy < 0) -> ScrollMessage(dy < 0 = Scroll DOWN)
        processor.processFrame(
            listOf(sample(0L, ptr(1L, 0f, 200f), ptr(2L, 50f, 200f))),
        )
        val naturalUpEvents = processor.processFrame(
            listOf(sample(16L, ptr(1L, 1f, 100f), ptr(2L, 51f, 100f))),
            scrollSpeed = 1.5f,
            naturalScroll = true,
        )
        val scrollNatural = messages(naturalUpEvents).single() as ScrollMessage
        // avgDyMm = -10 mm; minor axis dx = +0.1 mm suppressed by axis lock
        // dy = -10 * 0.10 * 1.5 = -1.5
        assertEquals(0f, scrollNatural.dx, 0.001f)
        assertEquals(-1.5f, scrollNatural.dy, 0.01f)

        // Release
        processor.processFrame(
            listOf(
                sample(
                    30L,
                    ptr(1L, 1f, 100f, pressed = false),
                    ptr(2L, 51f, 100f, pressed = false),
                ),
            ),
        )

        // Natural scroll = false: finger moves UP (dy < 0) -> ScrollMessage(dy > 0 = Scroll UP)
        processor.processFrame(
            listOf(sample(100L, ptr(3L, 0f, 200f), ptr(4L, 50f, 200f))),
        )
        val invertedEvents = processor.processFrame(
            listOf(sample(116L, ptr(3L, 0f, 100f), ptr(4L, 50f, 100f))),
            scrollSpeed = 1.0f,
            naturalScroll = false,
        )
        val scrollNonNatural = messages(invertedEvents).single() as ScrollMessage
        assertEquals(0f, scrollNonNatural.dx, 0.001f)
        assertEquals(1.0f, scrollNonNatural.dy, 0.01f)
    }

    @Test
    fun asymmetricTwoFingerLift_neverEmitsGhostMoveOrLeftClick() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f)

        processor.processFrame(
            listOf(sample(0L, ptr(1L, 0f, 0f), ptr(2L, 50f, 0f))),
        )
        // Enter TWO_FINGER_SCROLL
        val scrollEvents = processor.processFrame(
            listOf(sample(16L, ptr(1L, 0f, 60f), ptr(2L, 50f, 60f))),
        )
        assertTrue(messages(scrollEvents).single() is ScrollMessage)

        // Lift finger 2, keep finger 1 moving wildly -> NO MoveMessage, NO ClickMessage
        val afterFirstLift = processor.processFrame(
            listOf(sample(32L, ptr(1L, 0f, 60f), ptr(2L, 50f, 60f, pressed = false))),
        )
        assertTrue(afterFirstLift.isEmpty())

        val residualOneFinger = processor.processFrame(
            listOf(sample(48L, ptr(1L, 200f, 200f))),
        )
        assertTrue(residualOneFinger.isEmpty())

        // Lift final finger -> still no ghost tap
        val finalLift = processor.processFrame(
            listOf(sample(64L, ptr(1L, 200f, 200f, pressed = false))),
        )
        assertTrue(finalLift.isEmpty())
    }

    @Test
    fun pinchSendsAtomicPageZoomStepsAndIgnoresTheRemainingFinger() {
        val processor = GestureProcessor(254f, 254f, gestures = GesturePreferences(threeTap = ThreeTap.KEYBOARD))
        fun fingers(time: Long, spanPx: Float, y: Float = 100f) =
            sample(time, ptr(1, 150f - spanPx / 2f, y), ptr(2, 150f + spanPx / 2f, y))
        val spread = processor.processFrame(
            listOf(fingers(0, 100f), fingers(230, 140f), fingers(240, 160f), fingers(250, 210f)),
        )
        val ctrl = listOf(KeyModifier.CTRL)
        assertEquals(listOf(KeyMessage("plus", ctrl), KeyMessage("plus", ctrl)), messages(spread))

        assertEquals(
            listOf(KeyMessage("minus", ctrl)),
            messages(processor.processFrame(listOf(fingers(260, 140f, y = 160f)))),
        )
        assertTrue(processor.processFrame(listOf(
            sample(270, ptr(1, 80f, 160f), ptr(2, 220f, 160f), ptr(3, 150f, 190f)),
            sample(280, ptr(1, 80f, 190f)),
            sample(290, ptr(1, 80f, 190f, pressed = false)),
        )).isEmpty())

        val freshPinch = processor.processFrame(
            listOf(fingers(300, 180f), fingers(320, 120f), sample(330, ptr(2, 210f, 100f)), sample(340)),
        )
        assertEquals(listOf(KeyMessage("minus", ctrl)), messages(freshPinch))
    }

    @Test
    fun scrollingKeepsItsModeWhenFingerSpacingChanges() {
        val processor = GestureProcessor(254f, 254f)
        val events = processor.processFrame(listOf(
            sample(0, ptr(1, 100f, 100f), ptr(2, 200f, 100f)),
            sample(20, ptr(1, 100f, 160f), ptr(2, 200f, 158f)),
            sample(40, ptr(1, 55f, 180f), ptr(2, 245f, 180f)),
            sample(60),
        ))
        assertTrue(messages(events).single() is ScrollMessage)
    }

    @Test
    fun longPressDragAndDoubleTapDrag_releaseLeftOnLiftOrCancelAndIgnoreExtraFinger() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f)

        // 1. Long-press drag via onLongPressTick at >= 320 ms
        processor.processFrame(listOf(sample(1000L, ptr(1L, 0f, 0f))))
        assertTrue(processor.onLongPressTick(1200L).isEmpty())
        val engageEvents = processor.onLongPressTick(1320L)
        assertEquals(
            listOf(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)),
            messages(engageEvents),
        )
        assertEquals(listOf(HapticCue.DRAG_ENGAGE), haptics(engageEvents))
        assertTrue(processor.isDraggingActive)

        // Extra 2nd finger lands during drag -> primary drag still moves, never drops LEFT
        val dragMoveEvents = processor.processFrame(
            listOf(sample(1340L, ptr(1L, 30f, 10f), ptr(2L, 400f, 400f))),
        )
        assertEquals(listOf(MoveMessage(3.0f, 1.0f, 20)), messages(dragMoveEvents))
        assertTrue(processor.isDraggingActive)

        // Cancel mid-drag guarantees LEFT UP
        val cancelEvents = processor.onCancel()
        assertEquals(
            listOf(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)),
            messages(cancelEvents),
        )
        assertFalse(processor.isDraggingActive)

        // 2. Double-tap drag: tap 1 up at t=2000, finger down again at t=2100 within < 3.5 mm, move >= 1.5 mm
        processor.processFrame(listOf(sample(1950L, ptr(10L, 100f, 100f))))
        val tap1 = processor.processFrame(listOf(sample(2000L, ptr(10L, 100f, 100f, pressed = false))))
        assertEquals(listOf(ClickMessage(MouseButton.LEFT, 1)), messages(tap1))

        processor.processFrame(listOf(sample(2100L, ptr(11L, 105f, 100f))))
        val dtDragMove = processor.processFrame(listOf(sample(2120L, ptr(11L, 130f, 100f))))
        assertEquals(
            listOf(
                MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN),
                MoveMessage(2.5f, 0.0f, 20),
            ),
            messages(dtDragMove),
        )
        assertEquals(listOf(HapticCue.DRAG_ENGAGE), haptics(dtDragMove))

        val liftRelease = processor.processFrame(
            listOf(sample(2150L, ptr(11L, 130f, 100f, pressed = false))),
        )
        assertEquals(
            listOf(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)),
            messages(liftRelease),
        )
        assertFalse(processor.isDraggingActive)
    }

    private val down = MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)
    private val up = MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)
    private val click = ClickMessage(MouseButton.LEFT, 1)

    private fun tap(time: Long, x: Float = 0f, duration: Long = 30) = listOf(
        sample(time, ptr(1, x, 0f)), sample(time + duration, ptr(1, x, 0f, false)),
    )

    @Test
    fun lockSurvivesThreeStrokesAndLongPauseThenDropsWithoutClicking() {
        val pad = GestureProcessor(254f, 254f, true)
        val trace = tap(0) + tap(100) + (1..3).flatMap {
            val t = it * 6100L
            val x = it * 100f
            listOf(
                sample(t, ptr(2, x, 0f)),
                sample(t, ptr(2, x + 5, 0f)),
                sample(t + 20, ptr(2, x + 20, 0f, false)),
            )
        } + tap(19000)
        val sent = messages(pad.processFrame(trace))
        assertEquals(5, sent.size)
        assertEquals(down, sent.first())
        sent.subList(1, 4).forEach {
            assertEquals(2f, (it as MoveMessage).dx, 0.001f)
            assertEquals(20, it.dt)
        }
        assertEquals(up, sent.last())
        assertFalse(pad.isDraggingActive)
        assertTrue(pad.onCancel().isEmpty())
    }

    @Test
    fun lockTimeRadiusAndPendingCancellation() {
        val pad = GestureProcessor(254f, 254f, true)
        assertTrue(pad.processFrame(tap(0)).isEmpty())
        assertTrue(pad.onLongPressTick(279).isEmpty())
        assertEquals(listOf(click), messages(pad.onLongPressTick(280)))
        assertTrue(pad.onLongPressTick(300).isEmpty())
        assertEquals(listOf(click), messages(pad.processFrame(tap(400) + tap(680))))
        assertTrue(pad.onCancel().isEmpty())
        assertEquals(listOf(click), messages(pad.processFrame(tap(800) + tap(900, 61f))))
        assertEquals(listOf(click), messages(pad.onCancel(true)))
        assertEquals(listOf(click), messages(pad.processFrame(tap(1000) + tap(1100, duration = 180))))
        assertEquals(listOf(down), messages(pad.processFrame(tap(1500) + tap(1779, 60f))))
        assertTrue(pad.isLocked)
        assertEquals(listOf(up), messages(pad.onCancel()))
        assertTrue(pad.onCancel().isEmpty())
    }

    @Test
    fun secondHoldOrMotionLocksAndExtraPointersReleaseOnce() {
        val pad = GestureProcessor(254f, 254f, true)
        assertEquals(listOf(down), messages(pad.processFrame(tap(0) + tap(100, duration = 320))))
        assertTrue(pad.processFrame(tap(500, duration = 500)).isEmpty())
        val extra = listOf(
            sample(1100, ptr(1, 0f, 0f), ptr(2, 0f, 0f)),
            sample(1110, ptr(2, 0f, 0f)),
            sample(1120, ptr(2, 0f, 0f, false)),
        )
        assertEquals(listOf(up), messages(pad.processFrame(extra)))
        val moved = messages(pad.processFrame(tap(1200) + listOf(
            sample(1300, ptr(1, 0f, 0f)),
            sample(1300, ptr(1, 20f, 0f, false)),
        )))
        assertEquals(down, moved.first())
        assertEquals(1, (moved.last() as MoveMessage).dt)
        assertTrue(pad.isLocked)
        assertTrue(pad.processFrame(listOf(
            sample(1400, ptr(1, 0f, 0f)),
            sample(1410, ptr(1, 20f, 0f)),
            sample(1420, ptr(1, 0f, 0f, false)),
        )).isEmpty())
        assertTrue(pad.isLocked)
        assertEquals(listOf(up), messages(pad.processFrame(listOf(
            sample(1500, ptr(1, 0f, 0f)), sample(1510, ptr(2, 0f, 0f)),
        ))))
    }

    @Test
    fun secondFingerCancelsReservationAndLongPressStillReleasesOnLift() {
        val pad = GestureProcessor(254f, 254f, true)
        assertEquals(listOf(click, ClickMessage(MouseButton.RIGHT, 1)), messages(pad.processFrame(tap(0) + listOf(
            sample(100, ptr(1, 0f, 0f)),
            sample(110, ptr(1, 0f, 0f), ptr(2, 50f, 0f)),
            sample(120, ptr(2, 50f, 0f)),
            sample(130, ptr(2, 50f, 0f, false)),
        ))))
        assertEquals(listOf(down, up), messages(pad.processFrame(tap(500, duration = 350))))
    }
}
