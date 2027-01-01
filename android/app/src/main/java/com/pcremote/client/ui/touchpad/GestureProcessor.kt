package com.pcremote.client.ui.touchpad

import com.pcremote.client.data.TwoTap
import com.pcremote.client.data.ThreeTap
import com.pcremote.client.data.ThreeSwipe
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.data.GesturePreferences
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.ScrollMessage
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

data class TouchPointer(
    val id: Long,
    val xPx: Float,
    val yPx: Float,
    val pressed: Boolean,
)

data class TouchSample(
    val uptimeMs: Long,
    val pointers: List<TouchPointer>,
)

enum class HapticCue {
    TAP_LIGHT,
    TAP_MEDIUM,
    DRAG_ENGAGE,
    DRAG_DROP,
}

sealed interface GestureEvent {
    data class Message(val message: ClientMessage) : GestureEvent
    data object Keyboard : GestureEvent
    data class Seek(val seconds: Float) : GestureEvent
    data class Haptic(val cue: HapticCue) : GestureEvent
}

class GestureProcessor(
    xdpi: Float,
    ydpi: Float,
    private val dragLockEnabled: Boolean = false,
    private val gestures: GesturePreferences = GesturePreferences(),
) {
    private enum class State {
        IDLE,
        ONE_FINGER_DOWN,
        ONE_FINGER_MOVE,
        DRAGGING,
        TWO_FINGER_DOWN,
        TWO_FINGER_SCROLL,
        TWO_FINGER_ZOOM,
        THREE_FINGER_DOWN,
        TWO_FINGER_WAIT_ALL_UP,
    }

    private val safeXdpi: Float = if (xdpi.isFinite() && xdpi > 0f) xdpi else DEFAULT_DPI
    private val safeYdpi: Float = if (ydpi.isFinite() && ydpi > 0f) ydpi else DEFAULT_DPI

    private var state: State = State.IDLE
    private enum class Hold { NONE, CONTACT, LOCKED }
    private var hold = Hold.NONE
    val isLocked get() = hold == Hold.LOCKED
    val nextDeadlineMs: Long?
        get() = when {
            dragLockEnabled && hasLastTap -> lastTapUpTimeMs + LOCK_WINDOW_MS
            state == State.ONE_FINGER_DOWN && !isDraggingActive -> primaryDownTimeMs + LONG_PRESS_DRAG_MS
            else -> null
        }

    // Primary / 1-finger tracking
    private var primaryId: Long = -1L
    private var primaryDownTimeMs: Long = 0L
    private var primaryLastTimeMs: Long = 0L
    // A stationary frame sends nothing. Its hardware time still belongs to
    // the next delta on this contact, just as if it arrived in history.
    private var moveDtMs = 0
    private var primaryStartXpx: Float = 0f
    private var primaryStartYpx: Float = 0f
    private var primaryPrevXpx: Float = 0f
    private var primaryPrevYpx: Float = 0f
    private var primaryMaxTravelMm: Float = 0f
    private var isDoubleTapCandidate: Boolean = false

    // Last completed 1-finger tap (for double-tap drag detection)
    private var hasLastTap: Boolean = false
    private var lastTapUpTimeMs: Long = 0L
    private var lastTapXpx: Float = 0f
    private var lastTapYpx: Float = 0f

    // 2-finger tracking
    private var threeStarts = emptyList<TouchPointer>()
    private var threeStartedMs = 0L
    private var threeTapPossible = false
    private var remainingThree = 3

    private var fingerAId: Long = -1L
    private var fingerBId: Long = -1L
    private var fingerAStartXpx: Float = 0f
    private var fingerAStartYpx: Float = 0f
    private var fingerAPrevXpx: Float = 0f
    private var fingerAPrevYpx: Float = 0f
    private var fingerBStartXpx: Float = 0f
    private var fingerBStartYpx: Float = 0f
    private var fingerBPrevXpx: Float = 0f
    private var fingerBPrevYpx: Float = 0f
    private var twoFingerStartTimeMs: Long = 0L
    private var twoFingerMaxTravelMm: Float = 0f
    private var zoomStepSpanMm = 0f
    private var canEmitTwoFingerTapOnAllUp: Boolean = false

    val isDraggingActive: Boolean
        get() = hold != Hold.NONE

    fun processFrame(
        samples: List<TouchSample>,
        scrollSpeed: Float = 1.0f,
        naturalScroll: Boolean = true,
    ): List<GestureEvent> {
        if (samples.isEmpty()) return emptyList()

        val events = mutableListOf<GestureEvent>()
        var moveDxMm = 0f
        var moveDyMm = 0f
        var scrollDx = 0f
        var scrollDy = 0f

        fun flushMove() {
            if (moveDxMm != 0f || moveDyMm != 0f) {
                events.add(
                    GestureEvent.Message(
                        MoveMessage(
                            dx = moveDxMm,
                            dy = moveDyMm,
                            dt = moveDtMs.coerceAtLeast(1),
                        ),
                    ),
                )
                moveDxMm = 0f
                moveDyMm = 0f
                moveDtMs = 0
            }
        }

        fun flushScroll() {
            if (scrollDx != 0f || scrollDy != 0f) {
                events.add(
                    GestureEvent.Message(
                        ScrollMessage(
                            dx = scrollDx,
                            dy = scrollDy,
                        ),
                    ),
                )
                scrollDx = 0f
                scrollDy = 0f
            }
        }

        for (sample in samples) {
            val pressedPointers = sample.pointers.filter { it.pressed }
            val pressedCount = pressedPointers.size

            val now = sample.uptimeMs
            if (nextDeadlineMs?.let { now >= it } == true) {
                events.addAll(onLongPressTick(now))
            }

            // The held button outlives each contact. A reserved second tap and
            // each locked stroke share slop handling, including final up.
            val swapped = state == State.ONE_FINGER_DOWN && pressedCount == 1 &&
                pressedPointers.first().id != primaryId
            if ((isLocked && pressedCount > 1) || (dragLockEnabled && swapped)) {
                flushMove()
                events.addAll(onCancel())
                state = State.TWO_FINGER_WAIT_ALL_UP
                continue
            }
            if (dragLockEnabled && state == State.ONE_FINGER_DOWN &&
                (isLocked || isDoubleTapCandidate) && pressedCount <= 1
            ) {
                val pointer = sample.pointers.firstOrNull { it.id == primaryId }
                if (pointer != null) updateOneFingerTravel(pointer)
                val moved = primaryMaxTravelMm >= DOUBLE_TAP_DRAG_MOVE_MM
                val tap = pressedCount == 0 && now - primaryDownTimeMs < SINGLE_TAP_MAX_MS && !moved
                if (tap && isLocked) {
                    events.addAll(onCancel())
                    continue
                }
                if (!isLocked && (moved || tap)) engageLock(events)
                if (moved && pointer != null) {
                    moveDxMm += pxToMmX(pointer.xPx - primaryPrevXpx)
                    moveDyMm += pxToMmY(pointer.yPx - primaryPrevYpx)
                    moveDtMs += (now - primaryLastTimeMs).coerceAtLeast(1L).toInt()
                    primaryPrevXpx = pointer.xPx
                    primaryPrevYpx = pointer.yPx
                    primaryLastTimeMs = now
                }
                if (pressedCount == 0) {
                    flushMove()
                    if (!isLocked) emitClick(events)
                    resetActiveTrackingToIdle()
                }
                continue
            }

            if (pressedCount >= 3 && state != State.THREE_FINGER_DOWN && state != State.DRAGGING) {
                // Include motion on the frame where the extra contact arrives.
                val eligible = when (state) {
                    State.IDLE -> true
                    State.ONE_FINGER_DOWN -> pressedPointers.find { it.id == primaryId }?.let {
                        updateOneFingerTravel(it)
                        primaryMaxTravelMm < SINGLE_TAP_MAX_MM
                    } == true
                    State.TWO_FINGER_DOWN -> {
                        val a = pressedPointers.find { it.id == fingerAId }
                        val b = pressedPointers.find { it.id == fingerBId }
                        if (a != null) updateTwoFingerTravel(a, fingerAStartXpx, fingerAStartYpx)
                        if (b != null) updateTwoFingerTravel(b, fingerBStartXpx, fingerBStartYpx)
                        a != null && b != null && canEmitTwoFingerTapOnAllUp && twoFingerMaxTravelMm < TWO_FINGER_TAP_MAX_MM
                    }
                    else -> false
                }
                threeStartedMs = when (state) {
                    State.ONE_FINGER_DOWN -> primaryDownTimeMs
                    State.TWO_FINGER_DOWN -> twoFingerStartTimeMs
                    else -> now
                }
                canEmitTwoFingerTapOnAllUp = false
                // A click still waiting for a second tap was really made: send it first.
                if (dragLockEnabled && (hasLastTap || isDoubleTapCandidate)) emitClick(events)
                hasLastTap = false
                isDoubleTapCandidate = false
                if (pressedCount == 3 && eligible && now - threeStartedMs < TWO_FINGER_TAP_MAX_MS) {
                    threeStarts = pressedPointers
                    threeTapPossible = true
                    remainingThree = 3
                    state = State.THREE_FINGER_DOWN
                } else {
                    state = State.TWO_FINGER_WAIT_ALL_UP
                }
                continue
            }
            when (state) {
                State.THREE_FINGER_DOWN -> {
                    if (pressedCount > remainingThree || sample.pointers.any { p -> threeStarts.none { it.id == p.id } }) {
                        state = State.TWO_FINGER_WAIT_ALL_UP
                        continue
                    }
                    var left = remainingThree == 3 && sample.pointers.size == 3
                    var right = left
                    for (pointer in sample.pointers) {
                        val start = threeStarts.first { it.id == pointer.id }
                        val dx = pxToMmX(pointer.xPx - start.xPx)
                        val dy = pxToMmY(pointer.yPx - start.yPx)
                        if (hypot(dx, dy) >= TWO_FINGER_TAP_MAX_MM) threeTapPossible = false
                        left = left && dx <= -8f && -dx >= abs(dy) * 2
                        right = right && dx >= 8f && dx >= abs(dy) * 2
                    }
                    remainingThree = pressedCount
                    if (left || right) {
                        when (gestures.swipe) {
                            ThreeSwipe.BROWSER -> events.add(GestureEvent.Message(KeyMessage(if (left) "browser_back" else "browser_forward")))
                            ThreeSwipe.SEEK -> events.add(GestureEvent.Seek(if (left) -15f else 15f))
                            ThreeSwipe.OFF -> Unit
                        }
                        state = State.TWO_FINGER_WAIT_ALL_UP
                    } else if (pressedCount == 0 && threeTapPossible && now - threeStartedMs < TWO_FINGER_TAP_MAX_MS) {
                        when (gestures.threeTap) {
                            ThreeTap.KEYBOARD -> events.add(GestureEvent.Keyboard)
                            ThreeTap.PLAY -> events.add(GestureEvent.Message(MediaMessage(MediaAction.PLAY_PAUSE)))
                            ThreeTap.MUTE -> events.add(GestureEvent.Message(MediaMessage(MediaAction.VOLUME_MUTE)))
                            ThreeTap.FULLSCREEN -> events.add(GestureEvent.Message(KeyMessage("f")))
                            ThreeTap.OFF -> Unit
                        }
                    }
                    if (pressedCount == 0) resetActiveTrackingToIdle()
                }
                State.IDLE -> {
                    when {
                        pressedCount == 1 -> {
                            val pending = dragLockEnabled && hasLastTap
                            startOneFingerDown(pressedPointers[0], sample.uptimeMs)
                            if (pending && !isDoubleTapCandidate) emitClick(events)
                        }
                        pressedCount >= 2 -> {
                            if (dragLockEnabled && hasLastTap) emitClick(events)
                            startTwoFingerDown(pressedPointers[0], pressedPointers[1], sample.uptimeMs)
                        }
                    }
                }

                State.ONE_FINGER_DOWN -> {
                    when {
                        pressedCount >= 2 -> {
                            val second = pressedPointers.firstOrNull { it.id != primaryId } ?: pressedPointers[1]
                            val primaryPtr = pressedPointers.firstOrNull { it.id == primaryId } ?: pressedPointers[0]
                            // Staggered 2-finger touchdown before 1-finger move/drag started.
                            if (dragLockEnabled && isDoubleTapCandidate) emitClick(events)
                            isDoubleTapCandidate = false
                            updateOneFingerTravel(primaryPtr)
                            startTwoFingerDown(primaryPtr, second, primaryDownTimeMs,
                                allowTap = primaryPtr.id == primaryId && primaryMaxTravelMm < SINGLE_TAP_MAX_MM)
                        }
                        pressedCount == 0 -> {
                            val pointer = sample.pointers.firstOrNull { it.id == primaryId }
                            if (pointer != null) {
                                updateOneFingerTravel(pointer)
                            }
                            val elapsed = sample.uptimeMs - primaryDownTimeMs
                            if (elapsed < SINGLE_TAP_MAX_MS && primaryMaxTravelMm < SINGLE_TAP_MAX_MM) {
                                if (!dragLockEnabled) emitClick(events)
                                hasLastTap = true
                                lastTapUpTimeMs = sample.uptimeMs
                                lastTapXpx = pointer?.xPx ?: primaryPrevXpx
                                lastTapYpx = pointer?.yPx ?: primaryPrevYpx
                            }
                            resetActiveTrackingToIdle()
                        }
                        else -> {
                            val pointer = pressedPointers.firstOrNull { it.id == primaryId } ?: pressedPointers[0]
                            if (pointer.id != primaryId) {
                                // Unexpected pointer swap while down: restart cleanly.
                                startOneFingerDown(pointer, sample.uptimeMs)
                            } else {
                                val stepDxPx = pointer.xPx - primaryPrevXpx
                                val stepDyPx = pointer.yPx - primaryPrevYpx
                                val stepDtMs = (sample.uptimeMs - primaryLastTimeMs).coerceAtLeast(1L).toInt()
                                updateOneFingerTravel(pointer)
                                primaryPrevXpx = pointer.xPx
                                primaryPrevYpx = pointer.yPx
                                primaryLastTimeMs = sample.uptimeMs

                                if (isDoubleTapCandidate && primaryMaxTravelMm >= DOUBLE_TAP_DRAG_MOVE_MM) {
                                    state = State.DRAGGING
                                    hold = Hold.CONTACT
                                    events.add(
                                        GestureEvent.Message(
                                            MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN),
                                        ),
                                    )
                                    events.add(GestureEvent.Haptic(HapticCue.DRAG_ENGAGE))
                                    moveDxMm += pxToMmX(stepDxPx)
                                    moveDyMm += pxToMmY(stepDyPx)
                                    moveDtMs += stepDtMs
                                } else if (primaryMaxTravelMm >= SINGLE_TAP_MAX_MM ||
                                    (now - primaryDownTimeMs >= SINGLE_TAP_MAX_MS && primaryMaxTravelMm >= MOVE_START_MM)
                                ) {
                                    state = State.ONE_FINGER_MOVE
                                    isDoubleTapCandidate = false
                                    moveDxMm += pxToMmX(stepDxPx)
                                    moveDyMm += pxToMmY(stepDyPx)
                                    moveDtMs += stepDtMs
                                }
                            }
                        }
                    }
                }

                State.ONE_FINGER_MOVE -> {
                    when {
                        pressedCount == 0 -> {
                            val pointer = sample.pointers.firstOrNull { it.id == primaryId }
                            if (pointer != null) {
                                val dxPx = pointer.xPx - primaryPrevXpx
                                val dyPx = pointer.yPx - primaryPrevYpx
                                val dt = (sample.uptimeMs - primaryLastTimeMs).coerceAtLeast(1L).toInt()
                                moveDxMm += pxToMmX(dxPx)
                                moveDyMm += pxToMmY(dyPx)
                                moveDtMs += dt
                            }
                            flushMove()
                            resetActiveTrackingToIdle()
                        }
                        pressedCount >= 2 -> {
                            // Keep moving with primary or wait? If 2nd finger lands after already moving,
                            // switch to 2-finger scroll cleanly without emitting a tap.
                            flushMove()
                            val pA = pressedPointers.firstOrNull { it.id == primaryId } ?: pressedPointers[0]
                            val pB = pressedPointers.firstOrNull { it.id != pA.id } ?: pressedPointers[1]
                            startTwoFingerDown(pA, pB, sample.uptimeMs, allowTap = false)
                        }
                        else -> {
                            val pointer = pressedPointers.firstOrNull { it.id == primaryId }
                            if (pointer == null) {
                                flushMove()
                                resetActiveTrackingToIdle()
                            } else {
                                val dxPx = pointer.xPx - primaryPrevXpx
                                val dyPx = pointer.yPx - primaryPrevYpx
                                val dt = (sample.uptimeMs - primaryLastTimeMs).coerceAtLeast(1L).toInt()
                                moveDxMm += pxToMmX(dxPx)
                                moveDyMm += pxToMmY(dyPx)
                                moveDtMs += dt
                                primaryPrevXpx = pointer.xPx
                                primaryPrevYpx = pointer.yPx
                                primaryLastTimeMs = sample.uptimeMs
                            }
                        }
                    }
                }

                State.DRAGGING -> {
                    // Primary-pointer lock: ignore secondary pointers while dragging so LEFT never sticks.
                    val primaryPressed = pressedPointers.firstOrNull { it.id == primaryId }
                    if (primaryPressed == null) {
                        val liftedPrimary = sample.pointers.firstOrNull { it.id == primaryId }
                        if (liftedPrimary != null) {
                            val dxPx = liftedPrimary.xPx - primaryPrevXpx
                            val dyPx = liftedPrimary.yPx - primaryPrevYpx
                            val dt = (sample.uptimeMs - primaryLastTimeMs).coerceAtLeast(1L).toInt()
                            moveDxMm += pxToMmX(dxPx)
                            moveDyMm += pxToMmY(dyPx)
                            moveDtMs += dt
                        }
                        flushMove()
                        events.add(
                            GestureEvent.Message(
                                MouseButtonMessage(MouseButton.LEFT, MouseAction.UP),
                            ),
                        )
                        hold = Hold.NONE
                        if (pressedCount > 0) {
                            state = State.TWO_FINGER_WAIT_ALL_UP
                            canEmitTwoFingerTapOnAllUp = false
                        } else {
                            resetActiveTrackingToIdle()
                        }
                    } else {
                        val dxPx = primaryPressed.xPx - primaryPrevXpx
                        val dyPx = primaryPressed.yPx - primaryPrevYpx
                        val dt = (sample.uptimeMs - primaryLastTimeMs).coerceAtLeast(1L).toInt()
                        moveDxMm += pxToMmX(dxPx)
                        moveDyMm += pxToMmY(dyPx)
                        moveDtMs += dt
                        primaryPrevXpx = primaryPressed.xPx
                        primaryPrevYpx = primaryPressed.yPx
                        primaryLastTimeMs = sample.uptimeMs
                    }
                }

                State.TWO_FINGER_DOWN -> {
                    when {
                        pressedCount == 0 -> {
                            val ptrA = sample.pointers.firstOrNull { it.id == fingerAId }
                            val ptrB = sample.pointers.firstOrNull { it.id == fingerBId }
                            if (ptrA != null) updateTwoFingerTravel(ptrA, fingerAStartXpx, fingerAStartYpx)
                            if (ptrB != null) updateTwoFingerTravel(ptrB, fingerBStartXpx, fingerBStartYpx)
                            val elapsed = sample.uptimeMs - twoFingerStartTimeMs
                            if (canEmitTwoFingerTapOnAllUp &&
                                elapsed < TWO_FINGER_TAP_MAX_MS &&
                                twoFingerMaxTravelMm < TWO_FINGER_TAP_MAX_MM
                            ) {
                                emitTwoTap(events)
                            }
                            resetActiveTrackingToIdle()
                        }
                        pressedCount == 1 -> {
                            // Asymmetric lift: wait for all fingers up before returning to IDLE or evaluating right-tap.
                            sample.pointers.find { !it.pressed }?.let { lifted ->
                                when (lifted.id) {
                                    fingerAId -> updateTwoFingerTravel(lifted, fingerAStartXpx, fingerAStartYpx)
                                    fingerBId -> updateTwoFingerTravel(lifted, fingerBStartXpx, fingerBStartYpx)
                                }
                            }
                            val remaining = pressedPointers[0]
                            when (remaining.id) {
                                fingerAId -> updateTwoFingerTravel(remaining, fingerAStartXpx, fingerAStartYpx)
                                fingerBId -> {
                                    updateTwoFingerTravel(remaining, fingerBStartXpx, fingerBStartYpx)
                                    fingerAStartXpx = fingerBStartXpx
                                    fingerAStartYpx = fingerBStartYpx
                                }
                                else -> {
                                    canEmitTwoFingerTapOnAllUp = false
                                    fingerAStartXpx = remaining.xPx
                                    fingerAStartYpx = remaining.yPx
                                }
                            }
                            fingerAId = remaining.id
                            fingerAPrevXpx = remaining.xPx
                            fingerAPrevYpx = remaining.yPx
                            state = State.TWO_FINGER_WAIT_ALL_UP
                        }
                        else -> {
                            if (pressedPointers.none { it.id == fingerAId } || pressedPointers.none { it.id == fingerBId }) {
                                canEmitTwoFingerTapOnAllUp = false
                                state = State.TWO_FINGER_WAIT_ALL_UP
                                continue
                            }
                            val ptrA = pressedPointers.first { it.id == fingerAId }
                            val ptrB = pressedPointers.firstOrNull { it.id == fingerBId } ?: pressedPointers[1]
                            updateTwoFingerTravel(ptrA, fingerAStartXpx, fingerAStartYpx)
                            updateTwoFingerTravel(ptrB, fingerBStartXpx, fingerBStartYpx)

                            val span = twoFingerSpanMm(ptrA, ptrB)
                            val spanChange = abs(span - zoomStepSpanMm)
                            val centerDxMm = pxToMmX((ptrA.xPx - fingerAStartXpx + ptrB.xPx - fingerBStartXpx) * 0.5f)
                            val centerDyMm = pxToMmY((ptrA.yPx - fingerAStartYpx + ptrB.yPx - fingerBStartYpx) * 0.5f)
                            val centerTravel = hypot(centerDxMm, centerDyMm)
                            val travelA = hypot(pxToMmX(ptrA.xPx - fingerAStartXpx), pxToMmY(ptrA.yPx - fingerAStartYpx))
                            val travelB = hypot(pxToMmX(ptrB.xPx - fingerBStartXpx), pxToMmY(ptrB.yPx - fingerBStartYpx))
                            val anchoredPinch = minOf(travelA, travelB) < ANCHOR_MAX_MM &&
                                spanChange >= 0.8f * maxOf(travelA, travelB)
                            if (spanChange >= ZOOM_STEP_MM && (anchoredPinch || spanChange >= 2f * centerTravel)) {
                                state = State.TWO_FINGER_ZOOM
                                canEmitTwoFingerTapOnAllUp = false
                                emitZoomSteps(span, events)
                                continue
                            }

                            fingerAPrevXpx = ptrA.xPx
                            fingerAPrevYpx = ptrA.yPx
                            fingerBPrevXpx = ptrB.xPx
                            fingerBPrevYpx = ptrB.yPx

                            val elapsed = sample.uptimeMs - twoFingerStartTimeMs
                            if (!anchoredPinch && 2f * centerTravel >= spanChange &&
                                (twoFingerMaxTravelMm >= TWO_FINGER_TAP_MAX_MM ||
                                    (elapsed >= TWO_FINGER_TAP_MAX_MS && twoFingerMaxTravelMm >= 1.5f))
                            ) {
                                state = State.TWO_FINGER_SCROLL
                                canEmitTwoFingerTapOnAllUp = false
                                // Include the distance used to tell a scroll from a tap.
                                val (sdx, sdy) = computeScrollDelta(centerDxMm, centerDyMm, scrollSpeed, naturalScroll)
                                scrollDx += sdx
                                scrollDy += sdy
                            }
                        }
                    }
                }

                State.TWO_FINGER_SCROLL -> {
                    when {
                        pressedCount == 0 -> {
                            flushScroll()
                            resetActiveTrackingToIdle()
                        }
                        pressedCount == 1 -> {
                            // Asymmetric lift from scroll: ignore remaining finger until all fingers lift.
                            flushScroll()
                            state = State.TWO_FINGER_WAIT_ALL_UP
                            canEmitTwoFingerTapOnAllUp = false
                        }
                        else -> {
                            val ptrA = pressedPointers.firstOrNull { it.id == fingerAId } ?: pressedPointers[0]
                            val ptrB = pressedPointers.firstOrNull { it.id == fingerBId } ?: pressedPointers[1]

                            val avgDxMm = (pxToMmX(ptrA.xPx - fingerAPrevXpx) + pxToMmX(ptrB.xPx - fingerBPrevXpx)) * 0.5f
                            val avgDyMm = (pxToMmY(ptrA.yPx - fingerAPrevYpx) + pxToMmY(ptrB.yPx - fingerBPrevYpx)) * 0.5f

                            fingerAPrevXpx = ptrA.xPx
                            fingerAPrevYpx = ptrA.yPx
                            fingerBPrevXpx = ptrB.xPx
                            fingerBPrevYpx = ptrB.yPx

                            val (sdx, sdy) = computeScrollDelta(avgDxMm, avgDyMm, scrollSpeed, naturalScroll)
                            scrollDx += sdx
                            scrollDy += sdy
                        }
                    }
                }

                State.TWO_FINGER_ZOOM -> {
                    val a = pressedPointers.find { it.id == fingerAId }
                    val b = pressedPointers.find { it.id == fingerBId }
                    when {
                        pressedCount == 0 -> resetActiveTrackingToIdle()
                        a == null || b == null -> state = State.TWO_FINGER_WAIT_ALL_UP
                        else -> emitZoomSteps(twoFingerSpanMm(a, b), events)
                    }
                }

                State.TWO_FINGER_WAIT_ALL_UP -> {
                    if (pressedCount > 1 || pressedPointers.any { it.id != fingerAId }) canEmitTwoFingerTapOnAllUp = false
                    if (pressedCount == 0) {
                        if (canEmitTwoFingerTapOnAllUp) {
                            val remaining = sample.pointers.firstOrNull { it.id == fingerAId }
                            if (remaining != null) {
                                updateTwoFingerTravel(remaining, fingerAStartXpx, fingerAStartYpx)
                            }
                            val elapsed = sample.uptimeMs - twoFingerStartTimeMs
                            if (elapsed < TWO_FINGER_TAP_MAX_MS && twoFingerMaxTravelMm < TWO_FINGER_TAP_MAX_MM) {
                                emitTwoTap(events)
                            }
                        }
                        resetActiveTrackingToIdle()
                    } else if (canEmitTwoFingerTapOnAllUp) {
                        val remaining = pressedPointers.firstOrNull { it.id == fingerAId }
                        if (remaining != null) {
                            updateTwoFingerTravel(remaining, fingerAStartXpx, fingerAStartYpx)
                        }
                        val elapsed = sample.uptimeMs - twoFingerStartTimeMs
                        if (elapsed >= TWO_FINGER_TAP_MAX_MS || twoFingerMaxTravelMm >= TWO_FINGER_TAP_MAX_MM) {
                            canEmitTwoFingerTapOnAllUp = false
                        }
                    }
                }
            }
        }

        flushMove()
        flushScroll()
        return events
    }

    private fun emitTwoTap(events: MutableList<GestureEvent>) {
        val message = when (gestures.twoTap) {
            TwoTap.RIGHT -> ClickMessage(MouseButton.RIGHT, 1)
            TwoTap.MIDDLE -> ClickMessage(MouseButton.MIDDLE, 1)
            TwoTap.PLAY -> MediaMessage(MediaAction.PLAY_PAUSE)
            TwoTap.OFF -> return
        }
        events.add(GestureEvent.Message(message))
        events.add(GestureEvent.Haptic(HapticCue.TAP_MEDIUM))
    }

    private fun emitClick(events: MutableList<GestureEvent>) {
        events.add(GestureEvent.Message(ClickMessage(MouseButton.LEFT, 1)))
        events.add(GestureEvent.Haptic(HapticCue.TAP_LIGHT))
    }

    private fun engageLock(events: MutableList<GestureEvent>) {
        hold = Hold.LOCKED
        isDoubleTapCandidate = false
        events.add(GestureEvent.Message(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)))
        events.add(GestureEvent.Haptic(HapticCue.DRAG_ENGAGE))
    }

    fun onLongPressTick(uptimeMs: Long): List<GestureEvent> {
        val deadline = nextDeadlineMs ?: return emptyList()
        if (uptimeMs < deadline) return emptyList()
        val events = mutableListOf<GestureEvent>()
        if (hasLastTap) {
            hasLastTap = false
            emitClick(events)
        } else if (dragLockEnabled && isDoubleTapCandidate) {
            engageLock(events)
        } else {
            state = State.DRAGGING
            hold = Hold.CONTACT
            primaryLastTimeMs = deadline
            events.add(GestureEvent.Message(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)))
            events.add(GestureEvent.Haptic(HapticCue.DRAG_ENGAGE))
        }
        return events
    }

    fun onCancel(flushPending: Boolean = false): List<GestureEvent> {
        val events = mutableListOf<GestureEvent>()
        if (isDraggingActive) {
            events.add(GestureEvent.Message(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)))
            if (isLocked) events.add(GestureEvent.Haptic(HapticCue.DRAG_DROP))
        } else if (flushPending && dragLockEnabled && (hasLastTap || isDoubleTapCandidate)) {
            emitClick(events)
        }
        hold = Hold.NONE
        resetAll()
        return events
    }

    private fun startOneFingerDown(pointer: TouchPointer, uptimeMs: Long) {
        state = State.ONE_FINGER_DOWN
        moveDtMs = 0
        primaryId = pointer.id
        primaryDownTimeMs = uptimeMs
        primaryLastTimeMs = uptimeMs
        primaryStartXpx = pointer.xPx
        primaryStartYpx = pointer.yPx
        primaryPrevXpx = pointer.xPx
        primaryPrevYpx = pointer.yPx
        primaryMaxTravelMm = 0f

        isDoubleTapCandidate = if (hasLastTap && (uptimeMs - lastTapUpTimeMs) <= DOUBLE_TAP_WINDOW_MS) {
            val distMm = hypot(
                pxToMmX(pointer.xPx - lastTapXpx),
                pxToMmY(pointer.yPx - lastTapYpx),
            )
            if (dragLockEnabled) distMm <= LOCK_RADIUS_MM else distMm < SINGLE_TAP_MAX_MM
        } else {
            false
        }
        hasLastTap = false
    }

    private fun startTwoFingerDown(
        pointerA: TouchPointer,
        pointerB: TouchPointer,
        uptimeMs: Long,
        allowTap: Boolean = true,
    ) {
        state = State.TWO_FINGER_DOWN
        fingerAId = pointerA.id
        fingerBId = pointerB.id
        fingerAStartXpx = pointerA.xPx
        fingerAStartYpx = pointerA.yPx
        fingerAPrevXpx = pointerA.xPx
        fingerAPrevYpx = pointerA.yPx
        fingerBStartXpx = pointerB.xPx
        fingerBStartYpx = pointerB.yPx
        fingerBPrevXpx = pointerB.xPx
        fingerBPrevYpx = pointerB.yPx
        twoFingerStartTimeMs = uptimeMs
        twoFingerMaxTravelMm = 0f
        zoomStepSpanMm = twoFingerSpanMm(pointerA, pointerB)
        canEmitTwoFingerTapOnAllUp = allowTap
        hasLastTap = false
    }

    private fun updateOneFingerTravel(pointer: TouchPointer) {
        val travel = hypot(
            pxToMmX(pointer.xPx - primaryStartXpx),
            pxToMmY(pointer.yPx - primaryStartYpx),
        )
        primaryMaxTravelMm = max(primaryMaxTravelMm, travel)
    }

    private fun updateTwoFingerTravel(pointer: TouchPointer, startXpx: Float, startYpx: Float) {
        val travel = hypot(
            pxToMmX(pointer.xPx - startXpx),
            pxToMmY(pointer.yPx - startYpx),
        )
        twoFingerMaxTravelMm = max(twoFingerMaxTravelMm, travel)
    }

    private fun twoFingerSpanMm(a: TouchPointer, b: TouchPointer): Float =
        hypot(pxToMmX(a.xPx - b.xPx), pxToMmY(a.yPx - b.yPx))

    private fun emitZoomSteps(spanMm: Float, events: MutableList<GestureEvent>) {
        val delta = spanMm - zoomStepSpanMm
        if (!delta.isFinite()) return
        val steps = (delta / ZOOM_STEP_MM).toInt()
        if (steps == 0) return
        val message = KeyMessage(if (steps > 0) "plus" else "minus", listOf(KeyModifier.CTRL))
        repeat(abs(steps)) { events.add(GestureEvent.Message(message)) }
        zoomStepSpanMm += steps * ZOOM_STEP_MM
    }

    private fun computeScrollDelta(
        avgDxMm: Float,
        avgDyMm: Float,
        scrollSpeed: Float,
        naturalScroll: Boolean,
    ): Pair<Float, Float> {
        var effDxMm = avgDxMm
        var effDyMm = avgDyMm

        val absX = abs(effDxMm)
        val absY = abs(effDyMm)
        if (absY > absX * SCROLL_AXIS_LOCK_RATIO || (absY >= SCROLL_AXIS_DEADZONE_FLOOR_MM && absX < SCROLL_MINOR_AXIS_DEADZONE_MM)) {
            effDxMm = 0f
        } else if (absX > absY * SCROLL_AXIS_LOCK_RATIO || (absX >= SCROLL_AXIS_DEADZONE_FLOOR_MM && absY < SCROLL_MINOR_AXIS_DEADZONE_MM)) {
            effDyMm = 0f
        }

        val safeScrollSpeed = if (scrollSpeed.isFinite()) scrollSpeed else 1.0f
        val scale = SCROLL_NOTCHES_PER_MM * safeScrollSpeed
        // Wire sign convention (CONTEXT.md §6.4):
        // dy > 0 = UP, dy < 0 = DOWN; dx > 0 = RIGHT, dx < 0 = LEFT.
        val outDy = if (naturalScroll) effDyMm * scale else -effDyMm * scale
        val outDx = if (naturalScroll) -effDxMm * scale else effDxMm * scale
        return outDx to outDy
    }

    private fun pxToMmX(px: Float): Float = px / safeXdpi * MM_PER_INCH

    private fun pxToMmY(px: Float): Float = px / safeYdpi * MM_PER_INCH

    private fun resetActiveTrackingToIdle() {
        state = State.IDLE
        primaryId = -1L
        primaryMaxTravelMm = 0f
        isDoubleTapCandidate = false
        fingerAId = -1L
        fingerBId = -1L
        twoFingerMaxTravelMm = 0f
        canEmitTwoFingerTapOnAllUp = false
    }

    private fun resetAll() {
        resetActiveTrackingToIdle()
        hasLastTap = false
        lastTapUpTimeMs = 0L
    }

    companion object {
        const val DEFAULT_DPI = 160f
        const val MM_PER_INCH = 25.4f

        const val SINGLE_TAP_MAX_MS = 180L
        const val SINGLE_TAP_MAX_MM = 3.5f
        const val MOVE_START_MM = 1.5f
        const val TWO_FINGER_TAP_MAX_MS = 220L
        const val TWO_FINGER_TAP_MAX_MM = 4.5f
        const val LONG_PRESS_DRAG_MS = 320L
        const val LOCK_WINDOW_MS = 250L
        const val LOCK_RADIUS_MM = 6f
        const val DOUBLE_TAP_WINDOW_MS = 280L
        const val DOUBLE_TAP_DRAG_MOVE_MM = 1.5f
        const val SCROLL_NOTCHES_PER_MM = 0.10f

        private const val SCROLL_AXIS_LOCK_RATIO = 2.5f
        private const val ZOOM_STEP_MM = 5f
        private const val ANCHOR_MAX_MM = 1f
        private const val SCROLL_MINOR_AXIS_DEADZONE_MM = 0.15f
        private const val SCROLL_AXIS_DEADZONE_FLOOR_MM = 0.30f
    }
}
