"""Temporary, see test_aaa_diag.py."""
import gc
import os
import threading

import pytest

if os.environ.get("DIAG_GC") == "off":
    gc.disable()


@pytest.hookimpl(wrapper=True)
def pytest_runtest_call(item):  # type: ignore[no-untyped-def]
    if "list_sessions" in item.name:
        import ctypes

        kind, qualifier = ctypes.c_int(-9), ctypes.c_int(-9)
        hr = ctypes.windll.ole32.CoGetApartmentType(ctypes.byref(kind), ctypes.byref(qualifier))
        print(f"\nAPARTMENT before live: {hr & 0xFFFFFFFF:#x} type {kind.value} qualifier {qualifier.value}"
              f" threads {[t.name for t in threading.enumerate()]}", flush=True)
    return (yield)
