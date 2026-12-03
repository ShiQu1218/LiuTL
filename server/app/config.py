from __future__ import annotations

import ipaddress
from pathlib import Path
from typing import Self
from urllib.parse import urlsplit

from pydantic import AliasChoices, Field, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

from .models import MODEL_ID_MAX_LENGTH

MIN_REMOTE_BEARER_TOKEN_LENGTH = 32


class Settings(BaseSettings):
    """Runtime configuration loaded from environment variables or ``.env``."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        case_sensitive=False,
        extra="ignore",
    )

    lm_studio_base_url: str = "http://127.0.0.1:1234/v1"
    lm_studio_api_key: str | None = None
    translation_model: str = Field(
        default="qwen3.5-9b",
        min_length=1,
        max_length=MODEL_ID_MAX_LENGTH,
    )
    prompt_version: str = Field(
        default="2",
        min_length=1,
        max_length=64,
        pattern=r"^[A-Za-z0-9][A-Za-z0-9._-]*$",
    )
    lm_studio_timeout_seconds: float = Field(default=120.0, gt=0, le=600)
    lm_studio_ready_timeout_seconds: float = Field(default=5.0, gt=0, le=60)
    lm_studio_max_tokens: int = Field(default=8192, ge=256, le=131_072)

    sqlite_path: Path = Path("data/translations.db")
    cache_retention_days: int = Field(default=180, ge=1, le=36_500)
    api_bearer_token: str | None = None
    credential_encryption_key: str | None = None
    # Cloud models can take several minutes to return a non-streaming structured
    # translation for a large viewport batch. Keep this below the app transport
    # timeout so the client receives a structured 504 instead of disconnecting.
    cloud_api_timeout_seconds: float = Field(default=600.0, gt=0, le=600)
    cloud_models_timeout_seconds: float = Field(default=15.0, gt=0, le=60)
    # Wall-clock limit for every provider call of one /v1/translate request,
    # retries, split parts and link repair included. Below the app's 660 s read
    # timeout (and 720 s call timeout) so finished segments are returned before
    # the app disconnects; le leaves a minute for caching and the response.
    # CLOUD_REQUEST_DEADLINE_SECONDS, the former cloud-only name, is still accepted.
    request_deadline_seconds: float = Field(
        default=540.0,
        gt=0,
        le=600,
        validation_alias=AliasChoices(
            "request_deadline_seconds", "cloud_request_deadline_seconds"
        ),
    )
    chatgpt_web_bridge_url: str = "http://127.0.0.1:8765"
    # Optional shared secret sent as X-Bridge-Secret; must match the bridge's value.
    chatgpt_web_bridge_secret: str | None = None
    chatgpt_web_timeout_seconds: float = Field(default=180.0, gt=0, le=600)
    chatgpt_web_models_timeout_seconds: float = Field(default=15.0, gt=0, le=60)

    max_batch_items: int = Field(default=50, ge=1, le=200)
    max_item_chars: int = Field(default=12_000, ge=1, le=1_000_000)
    max_batch_chars: int = Field(default=30_000, ge=1, le=2_000_000)
    max_request_bytes: int = Field(default=512_000, ge=1_024, le=10_000_000)

    app_host: str = "127.0.0.1"
    app_port: int = Field(default=8787, ge=1, le=65_535)
    # Client-visible hostname used to decide whether remote access needs a token.
    # Direct runs fall back to APP_HOST when no separate entry point is configured.
    api_exposure_host: str | None = None
    tailscale_serve_enabled: bool = False
    log_level: str = "info"

    @field_validator("lm_studio_base_url")
    @classmethod
    def validate_lm_studio_base_url(cls, value: str) -> str:
        value = value.strip().rstrip("/")
        if not value.startswith(("http://", "https://")):
            raise ValueError("LM_STUDIO_BASE_URL must use http:// or https://")
        return value

    @field_validator("chatgpt_web_bridge_url")
    @classmethod
    def validate_chatgpt_web_bridge_url(cls, value: str) -> str:
        value = value.strip().rstrip("/")
        parsed = urlsplit(value)
        try:
            port = parsed.port
        except ValueError as exc:
            raise ValueError(
                "CHATGPT_WEB_BRIDGE_URL must contain a valid loopback port"
            ) from exc
        if (
            parsed.scheme != "http"
            or parsed.hostname != "127.0.0.1"
            or port is None
            or not 1 <= port <= 65_535
            or parsed.username is not None
            or parsed.password is not None
            or parsed.path not in {"", "/"}
            or parsed.query
            or parsed.fragment
        ):
            raise ValueError(
                "CHATGPT_WEB_BRIDGE_URL must use an explicit "
                "http://127.0.0.1:<port> loopback endpoint"
            )
        return value

    @field_validator("translation_model", "prompt_version", "app_host", "log_level")
    @classmethod
    def reject_blank_values(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("value must not be blank")
        return value

    @field_validator("api_exposure_host")
    @classmethod
    def normalize_api_exposure_host(cls, value: str | None) -> str | None:
        if value is None:
            return None
        value = value.strip().strip("[]").rstrip(".").lower()
        return value or None

    @field_validator("chatgpt_web_bridge_secret")
    @classmethod
    def require_ascii_bridge_secret(cls, value: str | None) -> str | None:
        if value is not None and not (value.isascii() and value.isprintable()):
            raise ValueError("CHATGPT_WEB_BRIDGE_SECRET must be printable ASCII")
        return value

    @model_validator(mode="after")
    def require_strong_token_for_remote_exposure(self) -> Self:
        exposure_host = self.api_exposure_host or self.app_host
        if self.tailscale_serve_enabled:
            if self.api_exposure_host is None:
                raise ValueError(
                    "API_EXPOSURE_HOST is required when TAILSCALE_SERVE_ENABLED=true"
                )
            if not _is_tailscale_magicdns_host(self.api_exposure_host):
                raise ValueError(
                    "API_EXPOSURE_HOST must be a full Tailscale MagicDNS .ts.net "
                    "hostname when TAILSCALE_SERVE_ENABLED=true"
                )
            if not (
                _is_loopback_host(self.app_host)
                or self.app_host.strip().strip("[]") in {"0.0.0.0", "::"}
            ):
                raise ValueError(
                    "APP_HOST must remain loopback (or a container wildcard) when "
                    "Tailscale Serve is enabled"
                )
        if _is_loopback_host(exposure_host):
            return self

        token = self.configured_api_token
        if token is None:
            raise ValueError(
                "API_BEARER_TOKEN is required when APP_HOST or "
                "API_EXPOSURE_HOST allows non-loopback access"
            )
        if len(token) < MIN_REMOTE_BEARER_TOKEN_LENGTH:
            raise ValueError(
                "API_BEARER_TOKEN must contain at least "
                f"{MIN_REMOTE_BEARER_TOKEN_LENGTH} characters for non-loopback access"
            )
        return self

    @property
    def configured_api_token(self) -> str | None:
        token = (self.api_bearer_token or "").strip()
        return token or None

    @property
    def configured_chatgpt_web_bridge_secret(self) -> str | None:
        secret = (self.chatgpt_web_bridge_secret or "").strip()
        return secret or None

    @property
    def trusted_hosts(self) -> list[str]:
        """Host header values accepted by the API, to block DNS rebinding."""

        app_host = self.app_host.strip().strip("[]").rstrip(".").lower()
        wildcard = app_host in {"0.0.0.0", "::"}
        if self.api_exposure_host is None and not _is_loopback_host(app_host):
            # Direct non-loopback binds already require a long bearer token and
            # clients may use any address of the machine, so the name is unknown.
            return ["*"]
        hosts = ["127.0.0.1", "localhost", "[::1]"]
        candidates = [self.api_exposure_host] + ([] if wildcard else [app_host])
        for host in candidates:
            host = _host_pattern(host)
            if host is not None and host not in hosts:
                hosts.append(host)
        return hosts

    @property
    def configured_lm_studio_api_key(self) -> str | None:
        token = (self.lm_studio_api_key or "").strip()
        return token or None

    @property
    def configured_credential_encryption_key(self) -> str | None:
        key = (self.credential_encryption_key or "").strip()
        return key or None


def _is_loopback_host(value: str) -> bool:
    normalized = value.strip().strip("[]").rstrip(".").lower()
    if normalized == "localhost":
        return True
    try:
        return ipaddress.ip_address(normalized).is_loopback
    except ValueError:
        return False


def _host_pattern(value: str | None) -> str | None:
    """Return a Host allowlist entry: IPv6 in brackets, any port dropped."""

    if not value or "*" in value:
        return None
    try:
        if ipaddress.ip_address(value).version == 6:
            return f"[{value}]"
    except ValueError:
        pass
    return value.rsplit(":", 1)[0] if ":" in value else value


def _is_tailscale_magicdns_host(value: str) -> bool:
    normalized = value.strip().strip("[]").rstrip(".").lower()
    if (
        not normalized.isascii()
        or not normalized.endswith(".ts.net")
        or "://" in normalized
        or "/" in normalized
    ):
        return False
    labels = normalized.split(".")
    return len(labels) >= 4 and all(
        label
        and len(label) <= 63
        and label[0].isalnum()
        and label[-1].isalnum()
        and all(character.isalnum() or character == "-" for character in label)
        for label in labels
    )
