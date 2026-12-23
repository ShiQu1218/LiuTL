from __future__ import annotations

import asyncio
import hashlib
import json
import sqlite3
import time
from collections.abc import Iterable, Sequence
from dataclasses import dataclass, field
from pathlib import Path

from .prompts import PROMPT_REVISION

CACHE_SCHEMA_VERSION = 2
CACHE_NAMESPACE_VERSION = 2
# Expired rows are purged at startup and then at most this often on writes.
PURGE_INTERVAL_SECONDS = 24 * 60 * 60


def build_cache_namespace(
    model: str,
    prompt_version: str,
    *,
    translation_context_key: str = "",
    glossary_version: int = 0,
) -> str:
    """Return an opaque client-cache namespace without exposing prompt details.

    The glossary version stays in the namespace so the app refetches a chapter
    after any glossary change; the server cache key is per-segment, so segments
    the change does not touch are still served from the server cache for free.
    """

    identity: dict[str, object] = {
        "namespaceVersion": CACHE_NAMESPACE_VERSION,
        "cacheSchemaVersion": CACHE_SCHEMA_VERSION,
        "model": model,
        "promptRevision": PROMPT_REVISION,
        "promptVersion": prompt_version,
    }
    if translation_context_key:
        identity["translationContext"] = translation_context_key
        identity["glossaryVersion"] = glossary_version
    canonical = json.dumps(
        identity,
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    )
    digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
    return f"sha256:{digest}"


@dataclass(frozen=True, slots=True)
class CacheIdentity:
    chapter_key: str
    model: str
    prompt_version: str
    source_language: str
    target_language: str
    source_text: str
    translation_context_key: str = ""
    # Hash of the glossary terms that occur in this segment, so an unrelated
    # term change does not invalidate it. Empty when no term matched.
    glossary_fingerprint: str = ""
    _key: str = field(init=False, repr=False, compare=False)

    def __post_init__(self) -> None:
        # This identity is immutable and the translation hot path reads its key
        # several times (lookup, de-duplication, write, and response assembly).
        # Build the JSON and SHA-256 digest once instead of repeating both for
        # every access.
        identity: dict[str, object] = {
            "version": CACHE_SCHEMA_VERSION,
            "chapterKey": self.chapter_key,
            "model": self.model,
            "promptRevision": PROMPT_REVISION,
            "promptVersion": self.prompt_version,
            "sourceLanguage": self.source_language,
            "targetLanguage": self.target_language,
            "sourceText": self.source_text,
        }
        if self.translation_context_key:
            identity["translationContext"] = self.translation_context_key
        if self.glossary_fingerprint:
            identity["glossaryFingerprint"] = self.glossary_fingerprint
        canonical = json.dumps(
            identity,
            ensure_ascii=False,
            sort_keys=True,
            separators=(",", ":"),
        )
        object.__setattr__(
            self,
            "_key",
            hashlib.sha256(canonical.encode("utf-8")).hexdigest(),
        )

    @property
    def key(self) -> str:
        return self._key


@dataclass(frozen=True, slots=True)
class CacheWrite:
    identity: CacheIdentity
    translated_text: str


class TranslationCache:
    """Small persistent SQLite cache with one connection per operation."""

    def __init__(self, path: Path, *, retention_days: int = 180) -> None:
        self.path = path.expanduser()
        self.retention_days = retention_days
        self._last_purge = time.monotonic()

    def _connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(str(self.path), timeout=30)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA busy_timeout = 30000")
        return connection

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
                CREATE TABLE IF NOT EXISTS translations (
                    cache_key TEXT PRIMARY KEY,
                    chapter_key TEXT NOT NULL,
                    model TEXT NOT NULL,
                    prompt_version TEXT NOT NULL,
                    source_language TEXT NOT NULL,
                    target_language TEXT NOT NULL,
                    source_text TEXT NOT NULL,
                    translated_text TEXT NOT NULL,
                    created_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    ),
                    updated_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    )
                )
                """
            )
            columns = {
                str(row[1])
                for row in connection.execute(
                    "PRAGMA table_info(translations)"
                ).fetchall()
            }
            if "prompt_version" not in columns:
                connection.execute(
                    "ALTER TABLE translations "
                    "ADD COLUMN prompt_version TEXT NOT NULL DEFAULT '1'"
                )
            connection.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_translations_chapter
                ON translations(chapter_key, model, source_language, target_language)
                """
            )
            self._purge_expired(connection)
            connection.commit()
        finally:
            connection.close()

    def _purge_expired(self, connection: sqlite3.Connection) -> None:
        # Rows are only upserted, so without this the table grows forever.
        connection.execute(
            "DELETE FROM translations "
            "WHERE updated_at < strftime('%Y-%m-%dT%H:%M:%fZ', 'now', ?)",
            (f"-{self.retention_days} days",),
        )
        self._last_purge = time.monotonic()

    async def ping(self) -> None:
        await asyncio.to_thread(self._ping_sync)

    def _ping_sync(self) -> None:
        connection = self._connect()
        try:
            connection.execute("SELECT 1 FROM translations LIMIT 1").fetchone()
        finally:
            connection.close()

    async def get_many(self, cache_keys: Sequence[str]) -> dict[str, str]:
        if not cache_keys:
            return {}
        unique_keys = tuple(dict.fromkeys(cache_keys))
        return await asyncio.to_thread(self._get_many_sync, unique_keys)

    def _get_many_sync(self, cache_keys: tuple[str, ...]) -> dict[str, str]:
        placeholders = ",".join("?" for _ in cache_keys)
        connection = self._connect()
        try:
            rows = connection.execute(
                f"SELECT cache_key, translated_text FROM translations "
                f"WHERE cache_key IN ({placeholders})",
                cache_keys,
            ).fetchall()
            return {str(row["cache_key"]): str(row["translated_text"]) for row in rows}
        finally:
            connection.close()

    async def put_many(self, writes: Iterable[CacheWrite]) -> None:
        records = tuple(writes)
        if records:
            await asyncio.to_thread(self._put_many_sync, records)

    def _put_many_sync(self, writes: tuple[CacheWrite, ...]) -> None:
        rows = [
            (
                write.identity.key,
                write.identity.chapter_key,
                write.identity.model,
                write.identity.prompt_version,
                write.identity.source_language,
                write.identity.target_language,
                write.identity.source_text,
                write.translated_text,
            )
            for write in writes
        ]
        connection = self._connect()
        try:
            connection.executemany(
                """
                INSERT INTO translations (
                    cache_key,
                    chapter_key,
                    model,
                    prompt_version,
                    source_language,
                    target_language,
                    source_text,
                    translated_text
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(cache_key) DO UPDATE SET
                    translated_text = excluded.translated_text,
                    updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                """,
                rows,
            )
            # put_many is the only way rows are added, so purging here keeps a
            # long-running server within retention without a restart.
            if time.monotonic() - self._last_purge >= PURGE_INTERVAL_SECONDS:
                self._purge_expired(connection)
            connection.commit()
        finally:
            connection.close()
