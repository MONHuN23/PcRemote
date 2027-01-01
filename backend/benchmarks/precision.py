"""Replay finger speeds through the installed ballistics code. No input or OS calls."""
from __future__ import annotations

from itertools import product
from statistics import median
from time import perf_counter_ns

from pcremote.ballistics import PointerBallistics


def timing() -> None:
    # GestureProcessorTest.stationaryFramesPreserveElapsedTimeWithoutExtraMoves
    scales = (1, 1.75, 2, 3)
    endpoints = []
    for dt in (10, 20):
        steps = []
        for dpi in scales:
            b = PointerBallistics()
            b.process(4, 0, 10, dpi)
            steps.append(sum(b.process(0.2, 0, dt, dpi)[0] for _ in range(40)))
        endpoints.append(steps)
        print(f"40 corrections, dt={dt} ms, physical px", steps)
    # Same stroke, adjacent controls. Vary the starting offset across a whole cell.
    for width in (8, 16):
        for split in endpoints:
            different = sum(
                (x / dpi + offset) // width != (y / dpi + offset) // width
                for x, y, dpi in zip(split, endpoints[1], scales, strict=True)
                for offset in range(width)
            )
            print(f"{width} logical px: {different}/{width * len(scales)} cells disagree with history")
    for dt in (10, 80):
        b = PointerBallistics()
        b.process(4, 0, 10, 3)
        print(f"resume dt={dt} ms, physical px", b.process(0.1, 0, dt, 3)[0])


def corrections() -> None:
    # One-dimensional slices through the centre of a row of adjacent controls.
    # Only the start of the correction is fixed. No endpoint is used to place a target.
    distances = []
    for dt, dpi, sensitivity, fast, slow, sign in product(
        (8, 16), (1, 1.75, 2, 3), (0.25, 1, 2, 4), (160, 320, 640), (5, 10, 12), (-1, 1)
    ):
        b = PointerBallistics()
        for _ in range(64 // dt):
            b.process(sign * fast * dt / 1000, 0, dt, dpi, sensitivity)
        total = sum(
            b.process(sign * slow * dt / 1000, 0, dt, dpi, sensitivity)[0]
            for _ in range(160 // dt)
        )
        distances.append(sign * total / dpi)
    for gap, width in ((0, 4), (1, 8), (2, 16), (6, 8)):
        short = sum(x < gap for x in distances)
        over = sum(x >= gap + width for x in distances)
        print(f"[{gap}, {gap + width}) short={short} hits={len(distances)-short-over} over={over}")


def trace(speeds: tuple[int, ...], dt: int = 8) -> int:
    b = PointerBallistics()
    return sum(b.process(v * dt / 1000, 0, dt, 2)[0] for v in speeds)


def controls() -> None:
    for name, speeds in {
        "steady": (10, 40, 100, 140, 400),
        "ramp": tuple(range(5, 201, 5)),
        "brake": tuple(range(200, 4, -5)),
        "browse": (45, 50, 40, 60, 50, 45, 35, 40),
        "flick": (320, 160, 400, 180),
        "dip": (320, 320, 10, 320),
        "variable": (100, 40, 80, 20, 70, 30),
        "reverse": (320, -10, -10, -10),
    }.items():
        if name == "steady":
            print(name, [trace((v,) * 100) for v in speeds])
        else:
            print(name, trace(speeds * 20))
    for v in (10, 12, 13, 16, 20, 30, 40, 60, 100, 140):
        print("after 320 ->", v, "mm/s:", trace((320, v), 16) - trace((320,), 16))


def cost() -> None:
    frames = [(v * 0.008, 0, 8) for v in (10, 8, 12, 60, 180, 320, 160, 10, 60, -80)] * 10000
    samples = []
    for _ in range(10):
        process = PointerBallistics().process
        start = perf_counter_ns()
        for x, y, dt in frames:
            process(x, y, dt)
        samples.append(round((perf_counter_ns() - start) / len(frames)))
    print("ns/frame", samples[1:], "median", median(samples[1:]))


if __name__ == "__main__":
    timing()
    corrections()
    controls()
    cost()
