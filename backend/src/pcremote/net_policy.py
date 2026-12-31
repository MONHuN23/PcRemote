"""Which clients may talk to this PC, and over which route.

Home network addresses may always try. The shared range that Tailscale and some internet
providers use is a separate route: it needs the owner's permission (M8.3). An address
says nothing about who is behind it. The PIN, the firewall and the VPN's own rules do.
"""
from __future__ import annotations

import ipaddress
from typing import TYPE_CHECKING, Literal

if TYPE_CHECKING:
    from .config import ServerConfig

Address = ipaddress.IPv4Address | ipaddress.IPv6Address
Route = Literal["lan", "remote"]

_SHARED = ipaddress.IPv4Network("100.64.0.0/10")
# "Private" for Python, but not the home network: Tailscale's IPv6 addresses (not supported)
# and tunnels that can carry any IPv4 address (Teredo, 6to4, local NAT64).
_NOT_LAN = tuple(ipaddress.IPv6Network(n) for n in (
    "fd7a:115c:a1e0::/48", "2001::/32", "2002::/16", "64:ff9b:1::/48"))


def _parse(ip: str) -> Address | None:
    try:
        addr = ipaddress.ip_address(ip.split("%")[0])
    except ValueError:
        return None
    return getattr(addr, "ipv4_mapped", None) or addr


def is_shared_address(ip: str) -> bool:
    """True for ``100.64.0.0/10`` (also written as IPv4-in-IPv6)."""
    addr = _parse(ip)
    return addr is not None and addr in _SHARED


def _is_lan(addr: Address) -> bool:
    if addr in _SHARED or any(addr in net for net in _NOT_LAN):
        return False
    return addr.is_private or addr.is_loopback or addr.is_link_local


def is_local_peer(ip: str) -> bool:
    """True for private, loopback and link-local addresses (IPv4, IPv6, IPv4-in-IPv6)."""
    addr = _parse(ip)
    return addr is not None and _is_lan(addr)


def client_route(peer: str, local: str, cfg: ServerConfig) -> Route | None:
    """The route of a connection from ``peer`` to this PC's ``local`` address; None = refuse.

    "remote" needs the switch, a PIN, exactly the allowed phone, and exactly the PC address
    that was on screen when the owner allowed it. Mixed pairs are never taken for the LAN.
    """
    client, here = _parse(peer), _parse(local)
    if client is None or here is None:
        return None
    if client in _SHARED or here in _SHARED:
        allowed = (cfg.remote_enabled and cfg.auth_enabled and bool(cfg.pin)
                   and cfg.remote_phone != cfg.remote_address
                   and str(client) == cfg.remote_phone and str(here) == cfg.remote_address)
        return "remote" if allowed else None
    if any(here in net for net in _NOT_LAN):
        return None
    return "lan" if _is_lan(client) else None
