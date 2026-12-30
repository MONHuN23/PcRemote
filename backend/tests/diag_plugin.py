"""Temporary, see test_aaa_diag.py: the program without the COM fix."""
from pcremote import win32_media

win32_media._keep_com_loaded = lambda: None
