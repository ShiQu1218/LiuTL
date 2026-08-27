from __future__ import annotations

from pathlib import Path

from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

from .models import MODEL_ID_MAX_LENGTH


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
        default="1",
        min_length=1,
        max_length=64,
        pattern=r"^[A-Za-z0-9][A-Za-z0-9._-]*$",
    )
    lm_studio_timeout_seconds: float = Field(default=120.0, gt=0, le=600)
    lm_studio_ready_timeout_seconds: float = Field(default=5.0, gt=0, le=60)
    lm_studio_max_tokens: int = Field(default=8192, ge=256, le=131_072)

    sqlite_path: Path = Path("data/translations.db")
    api_bearer_token: str | None = None
    credential_encryption_key: str | None = None
    cloud_api_timeout_seconds: float = Field(default=180.0, gt=0, le=600)
    cloud_models_timeout_seconds: float = Field(default=15.0, gt=0, le=60)

    max_batch_items: int = Field(default=50, ge=1, le=200)
    max_item_chars: int = Field(default=12_000, ge=1, le=1_000_000)
    max_batch_chars: int = Field(default=30_000, ge=1, le=2_000_000)
    max_request_bytes: int = Field(default=512_000, ge=1_024, le=10_000_000)

    app_host: str = "127.0.0.1"
    app_port: int = Field(default=8787, ge=1, le=65_535)
    log_level: str = "info"

    @field_validator("lm_studio_base_url")
    @classmethod
    def validate_lm_studio_base_url(cls, value: str) -> str:
        value = value.strip().rstrip("/")
        if not value.startswith(("http://", "https://")):
            raise ValueError("LM_STUDIO_BASE_URL must use http:// or https://")
        return value

    @field_validator("translation_model", "prompt_version", "app_host", "log_level")
    @classmethod
    def reject_blank_values(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("value must not be blank")
        return value

    @property
    def configured_api_token(self) -> str | None:
        token = (self.api_bearer_token or "").strip()
        return token or None

    @property
    def configured_lm_studio_api_key(self) -> str | None:
        token = (self.lm_studio_api_key or "").strip()
        return token or None

    @property
    def configured_credential_encryption_key(self) -> str | None:
        key = (self.credential_encryption_key or "").strip()
        return key or None
