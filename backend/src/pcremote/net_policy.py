"""Which client addresses belong to the local network."""
from __future__ import annotations

import ipaddress

_SHARED = ipaddress.ip_network("100.64.0.0/10")  # Tailscale and similar


def is_local_peer(ip: str) -> bool:
    """True for private, loopback and link-local addresses (IPv4, IPv6, IPv4-in-IPv6)."""
    try:
        addr = ipaddress.ip_address(ip.split("%")[0])
    except ValueError:
        return False
    addr = getattr(addr, "ipv4_mapped", None) or addr
    return addr.is_private or addr.is_loopback or addr.is_link_local or addr in _SHARED
