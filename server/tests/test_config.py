from __future__ import annotations

import pytest
from pydantic import ValidationError

from app.config import MIN_REMOTE_BEARER_TOKEN_LENGTH, Settings


def test_cloud_translation_timeout_allows_slow_non_streaming_responses() -> None:
    settings = Settings(_env_file=None)

    assert settings.cloud_api_timeout_seconds == 600


def test_non_loopback_direct_bind_requires_a_bearer_token() -> None:
    with pytest.raises(ValidationError, match="API_BEARER_TOKEN is required"):
        Settings(_env_file=None, app_host="10.0.0.10")


def test_non_loopback_direct_bind_rejects_a_short_bearer_token() -> None:
    with pytest.raises(ValidationError, match="at least 32 characters"):
        Settings(
            _env_file=None,
            app_host="10.0.0.10",
            api_bearer_token="too-short",
        )


def test_non_loopback_direct_bind_accepts_a_long_bearer_token() -> None:
    token = "a" * MIN_REMOTE_BEARER_TOKEN_LENGTH

    settings = Settings(
        _env_file=None,
        app_host="10.0.0.10",
        api_bearer_token=token,
    )

    assert settings.configured_api_token == token


def test_container_loopback_publication_does_not_require_a_token() -> None:
    settings = Settings(
        _env_file=None,
        app_host="0.0.0.0",
        api_exposure_host="127.0.0.1",
    )

    assert settings.configured_api_token is None


def test_container_remote_publication_requires_a_bearer_token() -> None:
    with pytest.raises(ValidationError, match="API_BEARER_TOKEN is required"):
        Settings(
            _env_file=None,
            app_host="0.0.0.0",
            api_exposure_host="translation.example.com",
        )


def test_tailscale_serve_requires_magicdns_host_and_long_token() -> None:
    token = "a" * MIN_REMOTE_BEARER_TOKEN_LENGTH
    settings = Settings(
        _env_file=None,
        app_host="127.0.0.1",
        api_exposure_host="translator.example-tailnet.ts.net",
        api_bearer_token=token,
        tailscale_serve_enabled=True,
    )

    assert settings.tailscale_serve_enabled is True
    assert settings.api_exposure_host == "translator.example-tailnet.ts.net"


def test_tailscale_magicdns_host_is_normalized() -> None:
    settings = Settings(
        _env_file=None,
        app_host="127.0.0.1",
        api_exposure_host="TRANSLATOR.EXAMPLE-TAILNET.TS.NET.",
        api_bearer_token="a" * MIN_REMOTE_BEARER_TOKEN_LENGTH,
        tailscale_serve_enabled=True,
    )

    assert settings.api_exposure_host == "translator.example-tailnet.ts.net"


def test_tailscale_serve_rejects_public_or_lan_hostnames() -> None:
    with pytest.raises(ValidationError, match="MagicDNS"):
        Settings(
            _env_file=None,
            app_host="127.0.0.1",
            api_exposure_host="translate.example.com",
            api_bearer_token="a" * MIN_REMOTE_BEARER_TOKEN_LENGTH,
            tailscale_serve_enabled=True,
        )


def test_tailscale_serve_allows_container_wildcard_only_with_host_exposure() -> None:
    settings = Settings(
        _env_file=None,
        app_host="0.0.0.0",
        api_exposure_host="translator.example-tailnet.ts.net",
        api_bearer_token="a" * MIN_REMOTE_BEARER_TOKEN_LENGTH,
        tailscale_serve_enabled=True,
    )

    assert settings.app_host == "0.0.0.0"


def test_chatgpt_web_bridge_must_use_explicit_ipv4_loopback() -> None:
    with pytest.raises(ValidationError, match="127.0.0.1"):
        Settings(
            _env_file=None,
            chatgpt_web_bridge_url="http://bridge.example.com:8765",
        )


@pytest.mark.parametrize(
    "url",
    (
        "http://127.0.0.1",
        "http://127.0.0.1:0",
        "http://127.0.0.1:65536",
    ),
)
def test_chatgpt_web_bridge_requires_a_valid_explicit_port(url: str) -> None:
    with pytest.raises(ValidationError, match="port|loopback"):
        Settings(_env_file=None, chatgpt_web_bridge_url=url)


def test_trusted_hosts_ignore_wildcards_and_ports_in_exposure_host() -> None:
    token = "x" * 32
    wildcard = Settings(_env_file=None, api_exposure_host="*", api_bearer_token=token)
    with_port = Settings(
        _env_file=None, api_exposure_host="node.example:443", api_bearer_token=token
    )
    ipv6 = Settings(
        _env_file=None, api_exposure_host="[fd7a::1]", api_bearer_token=token
    )

    assert "*" not in wildcard.trusted_hosts
    assert "node.example" in with_port.trusted_hosts
    assert "[fd7a::1]" in ipv6.trusted_hosts


def test_chatgpt_web_bridge_secret_must_be_ascii() -> None:
    with pytest.raises(ValidationError, match="CHATGPT_WEB_BRIDGE_SECRET"):
        Settings(_env_file=None, chatgpt_web_bridge_secret="密碼")


def test_request_deadline_accepts_the_former_cloud_only_env_name(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.delenv("REQUEST_DEADLINE_SECONDS", raising=False)
    monkeypatch.setenv("CLOUD_REQUEST_DEADLINE_SECONDS", "300")
    assert Settings(_env_file=None).request_deadline_seconds == 300

    monkeypatch.setenv("REQUEST_DEADLINE_SECONDS", "200")
    assert Settings(_env_file=None).request_deadline_seconds == 200


def test_request_deadline_must_end_before_the_app_read_timeout() -> None:
    # The app's OkHttp readTimeout is 11 minutes (660 s) with no bytes received;
    # a longer deadline would let the app disconnect first and lose every
    # finished segment.
    with pytest.raises(ValidationError):
        Settings(_env_file=None, request_deadline_seconds=650)
    assert Settings(_env_file=None, request_deadline_seconds=600).request_deadline_seconds == 600
