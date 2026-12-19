"""3-zone adaptive pointer ballistics with sub-pixel remainder carry-over.

Pure math (no Win32 imports). Converts physical finger movement
``(dx_mm, dy_mm, dt_ms)`` into integer pixel steps ``(step_x, step_y)``.
"""
from __future__ import annotations

import math
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from .config import BallisticsConfig

IDLE_RESET_MS = 80  # dt at/above this means the finger paused: start a fresh stroke


class PointerBallistics:
    """Velocity-dependent gain (px/mm) with EMA speed smoothing and remainder accumulation.

    Gain curve (``v`` = smoothed finger speed in mm/s):
      * ``v < v_low``:  flat ``g_min``
      * ``v_low <= v < v_high``: ``g_min + (g_max - g_min) * ((v - v_low) / (v_high - v_low)) ** power``
      * ``v >= v_high``: flat ``g_max``
    The result is multiplied by ``dpi_scale * sensitivity * damp_factor``; those
    multipliers never shift the physical ``v_low`` / ``v_high`` boundaries.
    """

    def __init__(
        self,
        v_low: float = 12.0,
        v_high: float = 140.0,
        g_min: float = 1.2,
        g_max: float = 14.0,
        power: float = 1.15,
        ema_alpha: float = 0.5,
    ) -> None:
        if not (0 < v_low < v_high and 0 < g_min <= g_max and power > 0 and 0 < ema_alpha <= 1):
            raise ValueError("inconsistent ballistics parameters")
        self.v_low = float(v_low)
        self.v_high = float(v_high)
        self.g_min = float(g_min)
        self.g_max = float(g_max)
        self.power = float(power)
        self.ema_alpha = float(ema_alpha)
        self.reset()

    @classmethod
    def from_config(cls, cfg: BallisticsConfig) -> PointerBallistics:
        return cls(cfg.v_low, cfg.v_high, cfg.g_min, cfg.g_max, cfg.power)

    def reset(self) -> None:
        """Clear EMA speed, last direction and sub-pixel remainders."""
        self._v_ema: float | None = None
        self._last_dir: tuple[float, float] | None = None
        self.rem_x = 0.0
        self.rem_y = 0.0

    def gain(self, v_mm_s: float) -> float:
        """Base gain in logical px/mm for a physical speed in mm/s."""
        if v_mm_s < self.v_low:
            return self.g_min
        if v_mm_s >= self.v_high:
            return self.g_max
        t = (v_mm_s - self.v_low) / (self.v_high - self.v_low)
        return self.g_min + (self.g_max - self.g_min) * t**self.power

    def process(
        self,
        dx_mm: float,
        dy_mm: float,
        dt_ms: int,
        dpi_scale: float = 1.0,
        sensitivity: float = 1.0,
        damp_factor: float = 1.0,
    ) -> tuple[int, int]:
        """Return the integer pixel step for one movement frame."""
        if not (math.isfinite(dx_mm) and math.isfinite(dy_mm)):
            return (0, 0)
        dt = max(float(dt_ms), 1.0)

        # Idle gap or >90 degree direction change: drop stale momentum and remainders.
        if dt >= IDLE_RESET_MS:
            self.reset()
        elif self._last_dir is not None and dx_mm * self._last_dir[0] + dy_mm * self._last_dir[1] < 0:
            self.reset()

        v_raw = math.hypot(dx_mm, dy_mm) / (dt / 1000.0)
        if self._v_ema is None:
            self._v_ema = v_raw
        else:
            self._v_ema = self.ema_alpha * v_raw + (1.0 - self.ema_alpha) * self._v_ema
        if dx_mm != 0.0 or dy_mm != 0.0:
            self._last_dir = (dx_mm, dy_mm)

        scale = self.gain(self._v_ema) * dpi_scale * sensitivity * damp_factor
        fx = self.rem_x + dx_mm * scale
        fy = self.rem_y + dy_mm * scale
        step_x = int(fx)  # truncate toward zero so remainders stay symmetric
        step_y = int(fy)
        self.rem_x = fx - step_x
        self.rem_y = fy - step_y
        return (step_x, step_y)
