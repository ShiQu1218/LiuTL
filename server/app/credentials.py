from __future__ import annotations

import asyncio
import binascii
import sqlite3
from pathlib import Path

from cryptography.fernet import Fernet, InvalidToken

from .models import TranslationProvider


class CredentialStoreError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class ProviderCredentialStore:
    """Stores cloud-provider API keys encrypted in the server SQLite database."""

    def __init__(self, path: Path, encryption_key: str | None) -> None:
        self.path = path.expanduser()
        self.encryption_key = encryption_key

    def _connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(str(self.path), timeout=30)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA busy_timeout = 30000")
        return connection

    def _fernet(self) -> Fernet:
        key = (self.encryption_key or "").strip()
        if not key:
            raise CredentialStoreError(
                503,
                "credential_encryption_not_configured",
                "CREDENTIAL_ENCRYPTION_KEY must be configured before storing cloud credentials",
            )
        try:
            return Fernet(key.encode("ascii"))
        except (UnicodeEncodeError, ValueError, binascii.Error) as exc:
            raise CredentialStoreError(
                503,
                "credential_encryption_key_invalid",
                "CREDENTIAL_ENCRYPTION_KEY is not a valid Fernet key",
            ) from exc

    async def initialize(self) -> None:
        await asyncio.to_thread(self._initialize_sync)

    def _initialize_sync(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        connection = self._connect()
        try:
            connection.execute("PRAGMA journal_mode = WAL")
            connection.execute("PRAGMA synchronous = NORMAL")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS provider_credentials (
                    provider TEXT PRIMARY KEY,
                    encrypted_api_key TEXT NOT NULL,
                    updated_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    )
                )
                """
            )
            connection.commit()
        finally:
            connection.close()

    async def is_configured(self, provider: TranslationProvider) -> bool:
        self._require_cloud_provider(provider)
        return await asyncio.to_thread(self._is_configured_sync, provider.value)

    def _is_configured_sync(self, provider: str) -> bool:
        connection = self._connect()
        try:
            row = connection.execute(
                "SELECT 1 FROM provider_credentials WHERE provider = ?",
                (provider,),
            ).fetchone()
            return row is not None
        finally:
            connection.close()

    async def save(self, provider: TranslationProvider, api_key: str) -> None:
        self._require_cloud_provider(provider)
        key = api_key.strip()
        if not key:
            raise CredentialStoreError(
                422,
                "provider_credential_invalid",
                "The API key must not be blank",
            )
        encrypted_api_key = self._fernet().encrypt(key.encode("utf-8")).decode("ascii")
        await asyncio.to_thread(
            self._save_sync,
            provider.value,
            encrypted_api_key,
        )

    def _save_sync(self, provider: str, encrypted_api_key: str) -> None:
        connection = self._connect()
        try:
            connection.execute(
                """
                INSERT INTO provider_credentials (provider, encrypted_api_key)
                VALUES (?, ?)
                ON CONFLICT(provider) DO UPDATE SET
                    encrypted_api_key = excluded.encrypted_api_key,
                    updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                """,
                (provider, encrypted_api_key),
            )
            connection.commit()
        finally:
            connection.close()

    async def load(self, provider: TranslationProvider) -> str | None:
        self._require_cloud_provider(provider)
        encrypted_api_key = await asyncio.to_thread(self._load_encrypted_sync, provider.value)
        if encrypted_api_key is None:
            return None
        try:
            return self._fernet().decrypt(encrypted_api_key.encode("ascii")).decode("utf-8")
        except (InvalidToken, UnicodeDecodeError, UnicodeEncodeError) as exc:
            raise CredentialStoreError(
                503,
                "credential_decryption_failed",
                "A stored cloud credential could not be decrypted",
            ) from exc

    def _load_encrypted_sync(self, provider: str) -> str | None:
        connection = self._connect()
        try:
            row = connection.execute(
                "SELECT encrypted_api_key FROM provider_credentials WHERE provider = ?",
                (provider,),
            ).fetchone()
            return None if row is None else str(row["encrypted_api_key"])
        finally:
            connection.close()

    @staticmethod
    def _require_cloud_provider(provider: TranslationProvider) -> None:
        if not provider.is_cloud:
            raise CredentialStoreError(
                422,
                "provider_credential_unsupported",
                "The local server provider does not use a cloud credential",
            )
