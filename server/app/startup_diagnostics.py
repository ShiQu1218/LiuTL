from __future__ import annotations

import ipaddress
import socket


def startup_diagnostics(
    host: str,
    port: int,
    *,
    exposure_host: str | None = None,
    tailscale_serve_enabled: bool = False,
) -> list[str]:
    """Return operator-facing bind and phone configuration guidance."""

    normalized_host = host.strip().strip("[]")
    display_host = f"[{normalized_host}]" if ":" in normalized_host else normalized_host
    messages = [f"Translation API bind: http://{display_host}:{port}"]

    if _is_loopback(normalized_host):
        messages.append(
            "APP_HOST is loopback-only; remote clients reach it through the private "
            "HTTPS entry point."
        )
        if tailscale_serve_enabled:
            messages.append(f"Tailscale Serve target: http://127.0.0.1:{port}")
        else:
            messages.append("Enable Tailscale Serve before connecting from the phone.")
    elif normalized_host in {"0.0.0.0", "::"}:
        messages.append(
            "WARNING: wildcard bind is for an internal container listener; publish "
            "the host port on loopback only."
        )
    else:
        messages.append(
            "WARNING: a direct non-loopback HTTP listener bypasses the intended "
            "Tailscale Serve boundary."
        )

    if exposure_host:
        messages.append(f"App API URL: https://{exposure_host.rstrip('.')}/")
    else:
        messages.append("Set API_EXPOSURE_HOST to this node's full MagicDNS hostname.")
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
        f"APP_HOST {host!r} is not assigned to this computer. Keep direct runs on "
        "127.0.0.1 or update server/.env to an address assigned to this host."
    ) from last_error


def _is_loopback(host: str) -> bool:
    if host.lower() == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False
