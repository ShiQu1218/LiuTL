from __future__ import annotations

from typing import NoReturn

import app.cache as cache_module
from app.cache import CacheIdentity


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
