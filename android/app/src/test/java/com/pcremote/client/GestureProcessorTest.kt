package com.pcremote.client

import com.pcremote.client.protocol.ClickMessage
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
}
