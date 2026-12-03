from __future__ import annotations

import asyncio
from contextlib import closing
import sqlite3
from pathlib import Path
from types import SimpleNamespace
from typing import NoReturn

import app.cache as cache_module
from app.cache import CacheIdentity, CacheWrite, TranslationCache


def test_cache_identity_key_is_computed_once(monkeypatch) -> None:
    identity = CacheIdentity(
        chapter_key="chapter-1",
        model="model-1",
        prompt_version="prompt-1",
        source_language="ja",
        target_language="zh-Hant-TW",
        source_text="source text",
    )
    expected = identity.key

    def fail_if_rehashed(*_args, **_kwargs) -> NoReturn:
        raise AssertionError("immutable cache identity was hashed more than once")

    monkeypatch.setattr(cache_module.hashlib, "sha256", fail_if_rehashed)

    assert identity.key == expected
    assert identity.key == expected


def test_initialize_deletes_rows_older_than_retention(tmp_path: Path) -> None:
    path = tmp_path / "translations.db"
    old = CacheIdentity("c", "m", "p", "en", "zh-Hant-TW", "old text")
    fresh = CacheIdentity("c", "m", "p", "en", "zh-Hant-TW", "fresh text")

    async def scenario() -> dict[str, str]:
        cache = TranslationCache(path, retention_days=30)
        await cache.initialize()
        await cache.put_many(
            [CacheWrite(old, "old"), CacheWrite(fresh, "fresh")]
        )
        with closing(sqlite3.connect(path)) as connection, connection:
            connection.execute(
                "UPDATE translations SET updated_at = "
                "strftime('%Y-%m-%dT%H:%M:%fZ', 'now', '-31 days') "
                "WHERE cache_key = ?",
                (old.key,),
            )
        await TranslationCache(path, retention_days=30).initialize()
        return await cache.get_many([old.key, fresh.key])

    assert asyncio.run(scenario()) == {fresh.key: "fresh"}


def test_put_many_purges_expired_rows_without_restart(
    tmp_path: Path, monkeypatch
) -> None:
    path = tmp_path / "translations.db"
    old = CacheIdentity("c", "m", "p", "en", "zh-Hant-TW", "old text")
    fresh = CacheIdentity("c", "m", "p", "en", "zh-Hant-TW", "fresh text")
    now = [1_000.0]
    monkeypatch.setattr(
        cache_module, "time", SimpleNamespace(monotonic=lambda: now[0])
    )

    async def scenario() -> dict[str, str]:
        cache = TranslationCache(path, retention_days=30)
        await cache.initialize()
        await cache.put_many([CacheWrite(old, "old")])
        with closing(sqlite3.connect(path)) as connection, connection:
            connection.execute(
                "UPDATE translations SET updated_at = "
                "strftime('%Y-%m-%dT%H:%M:%fZ', 'now', '-31 days')"
            )
        # A long-running server never re-runs initialize().
        now[0] += cache_module.PURGE_INTERVAL_SECONDS
        await cache.put_many([CacheWrite(fresh, "fresh")])
        return await cache.get_many([old.key, fresh.key])

    assert asyncio.run(scenario()) == {fresh.key: "fresh"}


def test_put_many_does_not_purge_more_often_than_the_interval(
    tmp_path: Path, monkeypatch
) -> None:
    path = tmp_path / "translations.db"
    old = CacheIdentity("c", "m", "p", "en", "zh-Hant-TW", "old text")
    fresh = CacheIdentity("c", "m", "p", "en", "zh-Hant-TW", "fresh text")
    monkeypatch.setattr(
        cache_module, "time", SimpleNamespace(monotonic=lambda: 1_000.0)
    )

    async def scenario() -> dict[str, str]:
        cache = TranslationCache(path, retention_days=30)
        await cache.initialize()
        await cache.put_many([CacheWrite(old, "old")])
        with closing(sqlite3.connect(path)) as connection, connection:
            connection.execute(
                "UPDATE translations SET updated_at = "
                "strftime('%Y-%m-%dT%H:%M:%fZ', 'now', '-31 days')"
            )
        await cache.put_many([CacheWrite(fresh, "fresh")])
        return await cache.get_many([old.key, fresh.key])

    assert asyncio.run(scenario()) == {old.key: "old", fresh.key: "fresh"}
