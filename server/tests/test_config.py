from __future__ import annotations

import pytest
from pydantic import ValidationError

from app.config import MIN_REMOTE_BEARER_TOKEN_LENGTH, Settings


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
