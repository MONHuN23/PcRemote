from __future__ import annotations

import pytest

from pcremote.ballistics import PointerBallistics
from pcremote.config import BallisticsConfig


def run(b: PointerBallistics, frames: int, dx: float, dy: float, dt: int, **kw) -> tuple[int, int]:
    sx = sy = 0
    for _ in range(frames):
        x, y = b.process(dx, dy, dt, **kw)
        sx += x
        sy += y
    return sx, sy


# --- gain curve ---------------------------------------------------------------

def test_gain_zones_and_boundaries():
    b = PointerBallistics()
    assert b.gain(0.0) == 1.2
    assert b.gain(11.999) == 1.2
    assert b.gain(12.0) == pytest.approx(1.2)
    assert b.gain(140.0) == pytest.approx(14.0)
    assert b.gain(500.0) == 14.0


def test_gain_continuous_at_zone_boundaries():
    b = PointerBallistics()
    eps = 1e-6
    assert abs(b.gain(12.0 - eps) - b.gain(12.0 + eps)) < 1e-4
    assert abs(b.gain(140.0 - eps) - b.gain(140.0 + eps)) < 1e-4


def test_gain_monotonic_and_saturates():
    b = PointerBallistics()
    prev = b.gain(0.0)
    for i in range(1, 2001):
        g = b.gain(i * 0.25)
        assert g >= prev - 1e-12
        prev = g
    assert b.gain(140.0) == b.gain(1000.0) == b.gain(10000.0) == 14.0


def test_gain_midpoint_formula():
    b = PointerBallistics()
    v = 76.0  # halfway through zone 2
    expected = 1.2 + (14.0 - 1.2) * 0.5**1.15
    assert b.gain(v) == pytest.approx(expected)


def test_from_config_and_custom_params():
    cfg = BallisticsConfig(v_low=10.0, v_high=100.0, g_min=2.0, g_max=8.0, power=1.0)
    b = PointerBallistics.from_config(cfg)
    assert b.gain(5.0) == 2.0
    assert b.gain(55.0) == pytest.approx(5.0)
    assert b.gain(100.0) == 8.0


def test_invalid_params_rejected():
    with pytest.raises(ValueError):
        PointerBallistics(v_low=50.0, v_high=10.0)
    with pytest.raises(ValueError):
        PointerBallistics(g_min=5.0, g_max=1.0)


# --- sub-pixel accumulation -----------------------------------------------------

def test_subpixel_creep_matches_theoretical_total():
    b = PointerBallistics()
    # 0.05 mm / 10 ms = 5 mm/s (zone 1): 0.06 px per frame, 1.2 px in 20 frames.
    sx, sy = run(b, 20, 0.05, 0.0, 10)
    assert sx != 0
    assert abs(sx - round(20 * 0.05 * 1.2)) <= 1
    assert sy == 0


def test_micro_movement_emits_pixel_every_few_frames():
    b = PointerBallistics()
    # 0.35 px/frame requires gain 1.2 => dx = 0.35 / 1.2 mm at dt=100? use dt=40 to stay in zone 1.
    dx = 0.35 / 1.2
    steps = [b.process(dx, 0.0, 40)[0] for _ in range(30)]
    assert all(s in (0, 1) for s in steps)
    assert sum(steps) == pytest.approx(30 * 0.35, abs=1)
    first = steps.index(1)
    assert first <= 3  # first pixel within ~3 frames


def test_negative_remainder_symmetry():
    pos, neg = PointerBallistics(), PointerBallistics()
    p = run(pos, 25, 0.05, -0.03, 10)
    n = run(neg, 25, -0.05, 0.03, 10)
    assert (p[0], p[1]) == (-n[0], -n[1])


def test_remainder_stays_below_one_pixel():
    b = PointerBallistics()
    for i in range(200):
        b.process(0.07 * ((i % 5) + 1), -0.04, 8)
        assert abs(b.rem_x) < 1 and abs(b.rem_y) < 1


# --- EMA / resets ---------------------------------------------------------------

def test_ema_smoothing_of_speed():
    b = PointerBallistics()
    b.process(1.0, 0.0, 10)  # 100 mm/s first sample
    assert b._v_ema == pytest.approx(100.0)
    b.process(0.0, 0.0, 10)  # 0 mm/s -> EMA halves
    assert b._v_ema == pytest.approx(50.0)
    b.process(0.5, 0.0, 10)  # 50 mm/s raw -> (50+50)/2
    assert b._v_ema == pytest.approx(50.0)


def test_idle_gap_resets_state():
    b = PointerBallistics()
    run(b, 10, 2.0, 0.0, 10)  # fast stroke builds a high EMA
    b.rem_x = 0.7
    out = b.process(0.05, 0.0, 80)  # >= 80 ms: reset, then evaluated as a fresh slow sample
    expected_v = 0.05 / 0.08
    assert b._v_ema == pytest.approx(expected_v)
    assert out == (0, 0)
    assert b.rem_x == pytest.approx(0.05 * 1.2)  # stale 0.7 remainder discarded


def test_just_below_idle_threshold_does_not_reset():
    b = PointerBallistics()
    b.process(1.0, 0.0, 10)
    b.process(0.01, 0.0, 79)
    assert b._v_ema == pytest.approx(0.5 * (0.01 / 0.079) + 0.5 * 100.0)


def test_direction_reversal_clears_momentum_and_remainder():
    b = PointerBallistics()
    run(b, 10, 2.0, 0.0, 10)  # 200 mm/s, zone 3
    assert b._v_ema > 140
    b.rem_x = 0.8
    b.rem_y = -0.4
    # Sudden reversal at slow speed: must not inherit the 200 mm/s momentum or +0.8 remainder.
    out = b.process(-0.05, 0.0, 10)
    assert b._v_ema == pytest.approx(5.0)
    assert out == (0, 0)  # would be (1, ...) / (0 with stale +0.8 rem -> 0.74) if remainder leaked
    assert b.rem_x == pytest.approx(-0.06)
    assert b.rem_y == 0.0


def test_reversal_reset_is_equivalent_to_fresh_instance():
    a, fresh = PointerBallistics(), PointerBallistics()
    run(a, 8, 1.5, 0.5, 10)
    for _ in range(10):
        assert a.process(-0.3, -0.1, 10) == fresh.process(-0.3, -0.1, 10)


def test_perpendicular_motion_is_not_a_reversal():
    b = PointerBallistics()
    b.process(1.0, 0.0, 10)
    b.process(0.0, 1.0, 10)  # dot == 0, 90 degrees exactly: keep EMA
    assert b._v_ema == pytest.approx(100.0)


def test_zero_frames_keep_last_direction():
    b = PointerBallistics()
    b.process(1.0, 0.0, 10)
    b.process(0.0, 0.0, 10)
    b.process(-1.0, 0.0, 10)  # reversal relative to last non-zero movement
    assert b._v_ema == pytest.approx(100.0)  # reset: fresh sample


def test_reset_clears_everything():
    b = PointerBallistics()
    run(b, 5, 0.3, 0.2, 10)
    b.reset()
    assert (b.rem_x, b.rem_y) == (0.0, 0.0)
    assert b._v_ema is None and b._last_dir is None


# --- multipliers ----------------------------------------------------------------

def test_sensitivity_and_dpi_linearity():
    # Same speed (zone 2) each frame, large step so rounding error is negligible.
    def total(**kw) -> int:
        b = PointerBallistics()
        return run(b, 100, 0.5, 0.0, 10, **kw)[0]  # 50 mm/s

    base = total()
    assert base > 200
    for k in (0.5, 2.0, 4.0):
        assert total(sensitivity=k) == pytest.approx(base * k, abs=1.5)
        assert total(dpi_scale=k) == pytest.approx(base * k, abs=1.5)
        assert total(damp_factor=k) == pytest.approx(base * k, abs=1.5)
    assert total(dpi_scale=1.5, sensitivity=2.0, damp_factor=0.5) == pytest.approx(base * 1.5, abs=1.5)


def test_sensitivity_does_not_shift_zone_boundaries():
    # Speed thresholds are physical: at 10 mm/s (zone 1) output is exactly dx * g_min * sens,
    # and 150 mm/s (zone 3) is exactly dx * g_max * sens, for any sensitivity.
    for sens in (0.25, 1.0, 4.0):
        slow = PointerBallistics()
        sx = slow.process(0.1, 0.0, 10, sensitivity=sens)[0] + slow.rem_x
        assert slow._v_ema == pytest.approx(10.0)
        assert sx == pytest.approx(0.1 * 1.2 * sens)
        fast = PointerBallistics()
        fx = fast.process(1.5, 0.0, 10, sensitivity=sens)[0] + fast.rem_x
        assert fast._v_ema == pytest.approx(150.0)
        assert fx == pytest.approx(1.5 * 14.0 * sens)


def test_fast_flick_hits_g_max():
    b = PointerBallistics()
    # 40 mm flick at 400 mm/s -> speed >> v_high, gain capped at 14 px/mm
    total = 0
    for _ in range(10):
        total += b.process(4.0, 0.0, 10)[0]
    assert total == pytest.approx(40 * 14.0, abs=1)


# --- robustness -----------------------------------------------------------------

def test_nan_and_inf_ignored():
    b = PointerBallistics()
    assert b.process(float("nan"), 1.0, 10) == (0, 0)
    assert b.process(float("inf"), 0.0, 10) == (0, 0)
    assert b._v_ema is None


def test_non_positive_dt_is_treated_as_1ms():
    b = PointerBallistics()
    out = b.process(0.1, 0.0, 0)
    assert b._v_ema == pytest.approx(100.0)
    assert out == (int(0.1 * b.gain(100.0)), 0)


def test_diagonal_speed_uses_euclidean_norm():
    b = PointerBallistics()
    b.process(0.3, 0.4, 10)  # 0.5 mm / 10 ms = 50 mm/s
    assert b._v_ema == pytest.approx(50.0)
