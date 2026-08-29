from __future__ import annotations

import ipaddress
import socket


def startup_diagnostics(host: str, port: int) -> list[str]:
    """Return operator-facing bind and phone configuration guidance."""

    normalized_host = host.strip().strip("[]")
    display_host = f"[{normalized_host}]" if ":" in normalized_host else normalized_host
    messages = [f"Translation API bind: http://{display_host}:{port}"]

    if _is_loopback(normalized_host):
        messages.append(
            "WARNING: APP_HOST is loopback-only; a VPN phone cannot reach this listener."
        )
        messages.append(
            "For phone access, keep this HTTP listener on loopback and place it behind "
            "a TLS reverse proxy; configure the app with that proxy's HTTPS URL."
        )
    elif normalized_host in {"0.0.0.0", "::"}:
        messages.append(
            "WARNING: wildcard bind is for an internal container listener; do not "
            "publish this raw HTTP port to a LAN or VPN."
        )
    else:
        messages.append(
            "WARNING: non-loopback HTTP listeners require a bearer token and must be "
            "placed behind a TLS reverse proxy before use from the app."
        )

    messages.append(
        "The app URL must use HTTPS and identify the TLS proxy serving this API, not merely "
        "the VPN gateway."
    )
    return messages


def require_bind_host_available(host: str) -> None:
    """Fail early when APP_HOST names an address absent from the current machine."""

    normalized_host = host.strip().strip("[]")
    if normalized_host in {"0.0.0.0", "::"}:
        return

    try:
        candidates = socket.getaddrinfo(
            normalized_host,
            0,
            type=socket.SOCK_STREAM,
            flags=socket.AI_PASSIVE,
        )
    except socket.gaierror as error:
        raise RuntimeError(
            f"APP_HOST {host!r} cannot be resolved; update server/.env."
        ) from error

    last_error: OSError | None = None
    for family, socket_type, protocol, _, socket_address in candidates:
        try:
            with socket.socket(family, socket_type, protocol) as probe:
                probe.bind(socket_address)
            return
        except OSError as error:
            last_error = error

    raise RuntimeError(
        f"APP_HOST {host!r} is not assigned to this computer. Reconnect the VPN "
        "or update server/.env to a currently assigned WireGuard/private LAN IP."
    ) from last_error


def _is_loopback(host: str) -> bool:
    if host.lower() == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False
