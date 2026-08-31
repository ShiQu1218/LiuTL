from unittest.mock import Mock, patch

import pytest

from app.startup_diagnostics import require_bind_host_available, startup_diagnostics


def test_loopback_bind_reports_tailscale_serve_url() -> None:
    messages = startup_diagnostics(
        "127.0.0.1",
        8787,
        exposure_host="translator.example-tailnet.ts.net",
        tailscale_serve_enabled=True,
    )

    assert messages[0] == "Translation API bind: http://127.0.0.1:8787"
    assert any("loopback-only" in message for message in messages)
    assert any("Tailscale Serve target" in message for message in messages)
    assert "App API URL: https://translator.example-tailnet.ts.net/" in messages


def test_private_bind_warns_that_it_bypasses_tailscale_serve() -> None:
    messages = startup_diagnostics("10.0.0.10", 8787)

    assert any("bypasses" in message for message in messages)
    assert all("loopback-only" not in message for message in messages)


def test_wildcard_bind_is_not_presented_as_a_phone_url() -> None:
    messages = startup_diagnostics("0.0.0.0", 8000)

    assert any("wildcard bind" in message for message in messages)
    assert "App API URL: http://0.0.0.0:8000/" not in messages


def test_ipv6_private_bind_warns_that_it_bypasses_tailscale_serve() -> None:
    messages = startup_diagnostics("fd00::6", 8787)

    assert any("bypasses" in message for message in messages)


def test_missing_configured_interface_has_an_actionable_error() -> None:
    fake_socket = Mock()
    fake_socket.__enter__ = Mock(return_value=fake_socket)
    fake_socket.__exit__ = Mock(return_value=False)
    fake_socket.bind.side_effect = OSError("address unavailable")

    with (
        patch(
            "app.startup_diagnostics.socket.getaddrinfo",
            return_value=[(2, 1, 6, "", ("10.0.0.10", 0))],
        ),
        patch("app.startup_diagnostics.socket.socket", return_value=fake_socket),
        pytest.raises(RuntimeError) as captured,
    ):
        require_bind_host_available("10.0.0.10")

    assert "not assigned to this computer" in str(captured.value)
    assert "127.0.0.1" in str(captured.value)


def test_wildcard_bind_does_not_require_a_specific_interface() -> None:
    with patch("app.startup_diagnostics.socket.getaddrinfo") as resolver:
        require_bind_host_available("0.0.0.0")

    resolver.assert_not_called()
