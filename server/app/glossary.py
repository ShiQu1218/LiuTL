from __future__ import annotations

import asyncio
import hashlib
import json
import re
import sqlite3
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Sequence
from urllib.parse import parse_qsl, unquote, urlsplit

from .models import (
    GlossaryTermRequest,
    GlossaryTermStatus,
    RetentionPolicy,
    TranslationContentType,
    TranslationContext,
)


CANDIDATE_TTL_DAYS = 30
CANDIDATE_ANALYSIS_TTL_DAYS = 90
MAX_GLOSSARY_TERMS_PER_REQUEST = 64
MAX_GLOSSARY_CHARACTERS_PER_REQUEST = 4_000
MAX_CANDIDATE_ANALYSES_PER_CHAPTER = 3
AUTO_CONFIRM_MIN_CONFIDENCE = 0.98

_ACTIVE_STATUSES = {
    GlossaryTermStatus.CONFIRMED.value,
    GlossaryTermStatus.LOCKED.value,
}
_AUTO_PERSISTENT_TYPES = {
    TranslationContentType.NOVEL,
    TranslationContentType.TECHNICAL,
    TranslationContentType.LOCALIZATION,
    TranslationContentType.FORMAL_DOCUMENT,
}
_AUTO_CONFIRMABLE_TYPES = {
    "person",
    "place",
    "organization",
    "title",
    "item",
    "skill",
    "term",
    "abbreviation",
}
_CHAPTER_TITLE_PATTERN = re.compile(
    r"(?:\s*[-|｜—–:：]\s*|\s+)?(?:"
    r"chapter\s*\d+[\w.-]*|chap\.?\s*\d+[\w.-]*|ch\.?\s*\d+[\w.-]*|"
    r"episode\s*\d+[\w.-]*|ep\.?\s*\d+[\w.-]*|volume\s*\d+[\w.-]*|"
    r"#\s*\d+[\w.-]*|"
    r"第\s*[0-9０-９零〇一二三四五六七八九十百千萬]+\s*[章話回節]|"
    r"(?<![0-9０-９\w])[0-9０-９]+\s*[章話回節])"
    r"(?:\s*[-|｜—–:：].*)?$",
    re.IGNORECASE,
)
_CHAPTER_MARKER_PATTERN = re.compile(
    r"(?:\bchapter\b|\bchap\.?(?:\s|$)|\bch\.?\s*\d+|\bepisode\b|\bep\.?\s*\d+|"
    r"\bvolume\b|(?:^|[\s\-|｜—–:：])#\s*\d+\b|"
    r"第\s*[0-9０-９零〇一二三四五六七八九十百千萬]+\s*[章話回節]|"
    r"(?<![0-9０-９\w])[0-9０-９]+\s*[章話回節])",
    re.IGNORECASE,
)
_NOVEL_CHAPTER_PATH_SEGMENT_PATTERN = re.compile(
    r"(?:chapters?|chap|episodes?|volume)(?:[-_.]?\d+[\w.-]*)?"
    r"|第\s*[0-9０-９零〇一二三四五六七八九十百千萬]+\s*[章話回節]",
    re.IGNORECASE,
)
_NUMERIC_CHAPTER_PATH_SEGMENT_PATTERN = re.compile(
    r"\d+(?:\.html?)?",
    re.IGNORECASE,
)
_KNOWN_NOVEL_HOSTS = frozenset(
    {
        "ncode.syosetu.com",
        "novel18.syosetu.com",
        "kakuyomu.jp",
        "syosetu.org",
    }
)
_NOVEL_IDENTIFIER_QUERY_KEYS = {
    "book",
    "bookid",
    "novel",
    "novelid",
    "series",
    "seriesid",
    "story",
    "storyid",
    "work",
    "workid",
}


class GlossaryStoreError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


@dataclass(frozen=True, slots=True)
class GlossaryCandidate:
    source_term: str
    target_term: str
    term_type: str
    confidence: float


@dataclass(frozen=True, slots=True)
class GlossaryTerm:
    id: int
    scope_id: str
    source_term: str
    target_term: str
    target_language: str
    term_type: str
    status: GlossaryTermStatus
    confidence: float
    occurrence_count: int


@dataclass(frozen=True, slots=True)
class ResolvedTranslationContext:
    scope_id: str | None
    content_type: TranslationContentType
    retention: RetentionPolicy
    confidence: float
    glossary_version: int

    @property
    def persists_terms(self) -> bool:
        return self.scope_id is not None and self.retention is RetentionPolicy.SCOPE

    @property
    def cache_context_key(self) -> str:
        if self.scope_id is not None:
            return f"scope:{self.scope_id}"
        if self.content_type is not TranslationContentType.GENERIC:
            return f"profile:{self.content_type.value}"
        return ""


class GlossaryStore:
    """SQLite-backed context resolver and glossary store.

    Translation text remains in the existing cache.  This store keeps only scope
    identity hashes, concise term records, and a small amount of aggregate
    evidence so a one-off generic translation does not become permanent memory.
    """

    def __init__(self, path: Path) -> None:
        self.path = path.expanduser()

    def _connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(str(self.path), timeout=30)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA busy_timeout = 30000")
        connection.execute("PRAGMA foreign_keys = ON")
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
                CREATE TABLE IF NOT EXISTS translation_scopes (
                    scope_id TEXT PRIMARY KEY,
                    content_type TEXT NOT NULL,
                    display_name TEXT NOT NULL,
                    identity_hash TEXT NOT NULL,
                    source_origin TEXT,
                    author TEXT,
                    glossary_version INTEGER NOT NULL DEFAULT 0,
                    created_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    ),
                    updated_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    )
                )
                """
            )
            connection.execute(
                """
                CREATE UNIQUE INDEX IF NOT EXISTS idx_translation_scopes_identity
                ON translation_scopes(content_type, identity_hash)
                """
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS glossary_terms (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    scope_id TEXT NOT NULL,
                    source_term TEXT NOT NULL,
                    source_normalized TEXT NOT NULL,
                    target_language TEXT NOT NULL,
                    target_term TEXT NOT NULL,
                    target_normalized TEXT NOT NULL,
                    term_type TEXT NOT NULL,
                    status TEXT NOT NULL,
                    confidence REAL NOT NULL,
                    occurrence_count INTEGER NOT NULL DEFAULT 0,
                    first_chapter_key TEXT,
                    last_chapter_key TEXT,
                    created_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    ),
                    updated_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    ),
                    FOREIGN KEY(scope_id) REFERENCES translation_scopes(scope_id)
                        ON DELETE CASCADE,
                    UNIQUE(scope_id, source_normalized, target_language)
                )
                """
            )
            connection.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_glossary_terms_active
                ON glossary_terms(scope_id, target_language, status, source_normalized)
                """
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS glossary_analysis_runs (
                    scope_id TEXT NOT NULL,
                    chapter_key TEXT NOT NULL,
                    target_language TEXT NOT NULL,
                    analysis_count INTEGER NOT NULL DEFAULT 0,
                    last_sample_key TEXT,
                    created_at TEXT NOT NULL DEFAULT (
                        strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    ),
                    PRIMARY KEY(scope_id, chapter_key, target_language),
                    FOREIGN KEY(scope_id) REFERENCES translation_scopes(scope_id)
                        ON DELETE CASCADE
                )
                """
            )
            analysis_columns = {
                str(row[1])
                for row in connection.execute(
                    "PRAGMA table_info(glossary_analysis_runs)"
                ).fetchall()
            }
            if "analysis_count" not in analysis_columns:
                connection.execute(
                    """
                    ALTER TABLE glossary_analysis_runs
                    ADD COLUMN analysis_count INTEGER NOT NULL DEFAULT 0
                    """
                )
            if "last_sample_key" not in analysis_columns:
                connection.execute(
                    """
                    ALTER TABLE glossary_analysis_runs
                    ADD COLUMN last_sample_key TEXT
                    """
                )
            connection.commit()
        finally:
            connection.close()

    async def resolve_context(
        self,
        context: TranslationContext | None,
    ) -> ResolvedTranslationContext:
        session_context = _session_context_if_not_persisted(context)
        if session_context is not None:
            return session_context
        return await asyncio.to_thread(self._resolve_context_sync, context)

    def _resolve_context_sync(
        self,
        context: TranslationContext | None,
    ) -> ResolvedTranslationContext:
        connection = self._connect()
        try:
            # Existing scopes need a consistent read only; reserve a write lock
            # only when this request actually creates a scope.
            connection.execute("BEGIN")
            resolved = self._resolve_context_in_connection(
                connection,
                context,
                create_scope=False,
            )
            if resolved is None:
                connection.rollback()
                connection.execute("BEGIN IMMEDIATE")
                resolved = self._resolve_context_in_connection(
                    connection,
                    context,
                    create_scope=True,
                )
            assert resolved is not None
            connection.commit()
            return resolved
        except BaseException:
            if connection.in_transaction:
                connection.rollback()
            raise
        finally:
            connection.close()

    def _resolve_context_in_connection(
        self,
        connection: sqlite3.Connection,
        context: TranslationContext | None,
        *,
        create_scope: bool = True,
    ) -> ResolvedTranslationContext | None:
        if context is None:
            return _session_context(TranslationContentType.GENERIC)

        content_type, confidence = _resolve_content_type(context)
        retention = _resolve_retention(context, content_type)
        if retention is RetentionPolicy.SESSION:
            return _session_context(content_type, confidence)

        identity = _scope_identity(context, content_type)
        if identity is None:
            return _session_context(content_type, confidence)

        explicit_scope_id = context.scope_id
        scope_id = explicit_scope_id or _generated_scope_id(content_type, identity)
        identity_hash = _hash(identity)

        existing = connection.execute(
            """
            SELECT scope_id, content_type, glossary_version
            FROM translation_scopes WHERE scope_id = ?
            """,
            (scope_id,),
        ).fetchone()
        if existing is not None:
            if str(existing["content_type"]) != content_type.value:
                raise GlossaryStoreError(
                    409,
                    "scope_type_conflict",
                    "The supplied scopeId is already assigned to another content type",
                )
            return ResolvedTranslationContext(
                scope_id=scope_id,
                content_type=content_type,
                retention=RetentionPolicy.SCOPE,
                confidence=confidence,
                glossary_version=int(existing["glossary_version"]),
            )

        by_identity = connection.execute(
            """
            SELECT scope_id, glossary_version
            FROM translation_scopes
            WHERE content_type = ? AND identity_hash = ?
            """,
            (content_type.value, identity_hash),
        ).fetchone()
        if by_identity is not None:
            return ResolvedTranslationContext(
                scope_id=str(by_identity["scope_id"]),
                content_type=content_type,
                retention=RetentionPolicy.SCOPE,
                confidence=confidence,
                glossary_version=int(by_identity["glossary_version"]),
            )

        if not create_scope:
            return None

        connection.execute(
            """
            INSERT INTO translation_scopes (
                scope_id, content_type, display_name, identity_hash, source_origin, author
            ) VALUES (?, ?, ?, ?, ?, ?)
            """,
            (
                scope_id,
                content_type.value,
                _display_name(context, content_type),
                identity_hash,
                _source_origin(context.source_url),
                context.author,
            ),
        )
        return ResolvedTranslationContext(
            scope_id=scope_id,
            content_type=content_type,
            retention=RetentionPolicy.SCOPE,
            confidence=confidence,
            glossary_version=0,
        )

    async def resolve_context_and_matching_terms(
        self,
        context: TranslationContext | None,
        target_language: str,
        source_texts: Sequence[str],
    ) -> tuple[ResolvedTranslationContext, list[GlossaryTerm]]:
        """Return the cache version and prompt terms from one SQLite snapshot."""

        session_context = _session_context_if_not_persisted(context)
        if session_context is not None:
            return session_context, []
        return await asyncio.to_thread(
            self._resolve_context_and_matching_terms_sync,
            context,
            target_language,
            tuple(source_texts),
        )

    def _resolve_context_and_matching_terms_sync(
        self,
        context: TranslationContext | None,
        target_language: str,
        source_texts: tuple[str, ...],
    ) -> tuple[ResolvedTranslationContext, list[GlossaryTerm]]:
        connection = self._connect()
        try:
            # A read transaction keeps the version and prompt terms on one
            # snapshot without serialising normal translation requests. New
            # scopes restart under an immediate write transaction.
            connection.execute("BEGIN")
            resolved = self._resolve_context_in_connection(
                connection,
                context,
                create_scope=False,
            )
            if resolved is None:
                connection.rollback()
                connection.execute("BEGIN IMMEDIATE")
                resolved = self._resolve_context_in_connection(
                    connection,
                    context,
                    create_scope=True,
                )
            assert resolved is not None
            terms = self._matching_terms_in_connection(
                connection,
                resolved,
                target_language,
                source_texts,
            )
            connection.commit()
            return resolved, terms
        except BaseException:
            if connection.in_transaction:
                connection.rollback()
            raise
        finally:
            connection.close()

    async def glossary_version(self, scope_id: str) -> int:
        return await asyncio.to_thread(self._glossary_version_sync, scope_id)

    def _glossary_version_sync(self, scope_id: str) -> int:
        connection = self._connect()
        try:
            row = _scope_row(connection, scope_id)
            return int(row["glossary_version"])
        finally:
            connection.close()

    async def list_terms(
        self,
        scope_id: str,
        target_language: str | None = None,
    ) -> tuple[int, list[GlossaryTerm]]:
        return await asyncio.to_thread(
            self._list_terms_sync,
            scope_id,
            target_language,
        )

    def _list_terms_sync(
        self,
        scope_id: str,
        target_language: str | None,
    ) -> tuple[int, list[GlossaryTerm]]:
        connection = self._connect()
        try:
            # Keep the returned glossary version and term rows on one read snapshot.
            connection.execute("BEGIN")
            scope = _scope_row(connection, scope_id)
            if target_language is None:
                rows = connection.execute(
                    """
                    SELECT * FROM glossary_terms WHERE scope_id = ?
                    ORDER BY CASE status WHEN 'locked' THEN 0 WHEN 'confirmed' THEN 1
                        WHEN 'candidate' THEN 2 ELSE 3 END,
                        source_normalized
                    """,
                    (scope_id,),
                ).fetchall()
            else:
                rows = connection.execute(
                    """
                    SELECT * FROM glossary_terms
                    WHERE scope_id = ? AND target_language = ?
                    ORDER BY CASE status WHEN 'locked' THEN 0 WHEN 'confirmed' THEN 1
                        WHEN 'candidate' THEN 2 ELSE 3 END,
                        source_normalized
                    """,
                    (scope_id, target_language),
                ).fetchall()
            result = int(scope["glossary_version"]), [
                _term_from_row(row) for row in rows
            ]
            connection.commit()
            return result
        except BaseException:
            if connection.in_transaction:
                connection.rollback()
            raise
        finally:
            connection.close()

    async def upsert_term(
        self,
        scope_id: str,
        payload: GlossaryTermRequest,
    ) -> tuple[int, GlossaryTerm]:
        return await asyncio.to_thread(self._upsert_term_sync, scope_id, payload)

    def _upsert_term_sync(
        self,
        scope_id: str,
        payload: GlossaryTermRequest,
    ) -> tuple[int, GlossaryTerm]:
        source_normalized = normalize_term(payload.source_term)
        target_normalized = normalize_term(payload.target_term)
        term_type = normalize_term_type(payload.term_type)
        connection = self._connect()
        try:
            connection.execute("BEGIN IMMEDIATE")
            _scope_row(connection, scope_id)
            existing = connection.execute(
                """
                SELECT * FROM glossary_terms
                WHERE scope_id = ? AND source_normalized = ? AND target_language = ?
                """,
                (scope_id, source_normalized, payload.target_language),
            ).fetchone()
            before_active = existing is not None and str(existing["status"]) in _ACTIVE_STATUSES
            previous_values = (
                str(existing["source_term"]),
                str(existing["target_term"]),
                str(existing["term_type"]),
                str(existing["status"]),
            ) if existing is not None else None
            connection.execute(
                """
                INSERT INTO glossary_terms (
                    scope_id, source_term, source_normalized, target_language,
                    target_term, target_normalized, term_type, status, confidence,
                    occurrence_count
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                ON CONFLICT(scope_id, source_normalized, target_language) DO UPDATE SET
                    source_term = excluded.source_term,
                    target_term = excluded.target_term,
                    target_normalized = excluded.target_normalized,
                    term_type = excluded.term_type,
                    status = excluded.status,
                    confidence = excluded.confidence,
                    updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                """,
                (
                    scope_id,
                    payload.source_term,
                    source_normalized,
                    payload.target_language,
                    payload.target_term,
                    target_normalized,
                    term_type,
                    payload.status.value,
                    payload.confidence,
                ),
            )
            row = connection.execute(
                """
                SELECT * FROM glossary_terms
                WHERE scope_id = ? AND source_normalized = ? AND target_language = ?
                """,
                (scope_id, source_normalized, payload.target_language),
            ).fetchone()
            assert row is not None
            after_active = str(row["status"]) in _ACTIVE_STATUSES
            changed_active_term = previous_values != (
                str(row["source_term"]),
                str(row["target_term"]),
                str(row["term_type"]),
                str(row["status"]),
            )
            if before_active != after_active or (after_active and changed_active_term):
                version = _increment_glossary_version(connection, scope_id)
            else:
                version = int(_scope_row(connection, scope_id)["glossary_version"])
            connection.commit()
            return version, _term_from_row(row)
        except BaseException:
            if connection.in_transaction:
                connection.rollback()
            raise
        finally:
            connection.close()

    async def matching_terms(
        self,
        resolved: ResolvedTranslationContext,
        target_language: str,
        source_texts: Sequence[str],
    ) -> list[GlossaryTerm]:
        if not resolved.persists_terms or not source_texts:
            return []
        return await asyncio.to_thread(
            self._matching_terms_sync,
            resolved,
            target_language,
            tuple(source_texts),
        )

    def _matching_terms_sync(
        self,
        resolved: ResolvedTranslationContext,
        target_language: str,
        source_texts: tuple[str, ...],
    ) -> list[GlossaryTerm]:
        connection = self._connect()
        try:
            return self._matching_terms_in_connection(
                connection,
                resolved,
                target_language,
                source_texts,
            )
        finally:
            connection.close()

    def _matching_terms_in_connection(
        self,
        connection: sqlite3.Connection,
        resolved: ResolvedTranslationContext,
        target_language: str,
        source_texts: Sequence[str],
    ) -> list[GlossaryTerm]:
        if (
            not resolved.persists_terms
            or resolved.scope_id is None
            or not source_texts
        ):
            return []
        rows = connection.execute(
            """
            SELECT * FROM glossary_terms
            WHERE scope_id = ? AND target_language = ?
                AND status IN ('confirmed', 'locked')
            """,
            (resolved.scope_id, target_language),
        ).fetchall()
        if not rows:
            return []
        normalized_sources = tuple(
            normalized
            for text in source_texts
            if (normalized := normalize_term(text))
        )
        if not normalized_sources:
            return []
        ranked_rows: list[tuple[sqlite3.Row, int]] = []
        for row in rows:
            source = str(row["source_normalized"])
            occurrences = sum(
                term_occurrence_count(source, text) for text in normalized_sources
            )
            if occurrences > 0:
                ranked_rows.append((row, occurrences))
        ranked_rows.sort(
            key=lambda match: (
                str(match[0]["status"]) != GlossaryTermStatus.LOCKED.value,
                -match[1],
                -len(str(match[0]["source_normalized"])),
                -float(match[0]["confidence"]),
                int(match[0]["id"]),
            )
        )
        selected: list[GlossaryTerm] = []
        selected_characters = 0
        for row, _ in ranked_rows:
            term = _term_from_row(row)
            term_characters = len(term.source_term) + len(term.target_term)
            if (
                len(selected) >= MAX_GLOSSARY_TERMS_PER_REQUEST
                or selected_characters + term_characters
                > MAX_GLOSSARY_CHARACTERS_PER_REQUEST
            ):
                continue
            selected.append(term)
            selected_characters += term_characters
        return selected

    async def should_collect_candidate_analysis(
        self,
        resolved: ResolvedTranslationContext,
        chapter_key: str,
        target_language: str,
        source_texts: Sequence[str],
    ) -> bool:
        """Check whether a successful translation may collect candidates.

        This intentionally does not consume the quota: provider failures must be
        retriable with the same candidate-analysis request.
        """

        if not resolved.persists_terms or resolved.scope_id is None:
            return False
        return await asyncio.to_thread(
            self._should_collect_candidate_analysis_sync,
            resolved.scope_id,
            _stored_chapter_key(chapter_key),
            target_language,
            _hash("\u001e".join(normalize_term(text) for text in source_texts)),
        )

    def _should_collect_candidate_analysis_sync(
        self,
        scope_id: str,
        chapter_key: str,
        target_language: str,
        sample_key: str,
    ) -> bool:
        connection = self._connect()
        try:
            existing = connection.execute(
                """
                SELECT analysis_count, last_sample_key
                FROM glossary_analysis_runs
                WHERE scope_id = ? AND chapter_key = ? AND target_language = ?
                  AND julianday(created_at) >= julianday('now', ?)
                """,
                (
                    scope_id,
                    chapter_key,
                    target_language,
                    f"-{CANDIDATE_ANALYSIS_TTL_DAYS} days",
                ),
            ).fetchone()
            return existing is None or (
                str(existing["last_sample_key"] or "") != sample_key
                and int(existing["analysis_count"])
                < MAX_CANDIDATE_ANALYSES_PER_CHAPTER
            )
        finally:
            connection.close()

    async def record_successful_candidate_analysis(
        self,
        resolved: ResolvedTranslationContext,
        chapter_key: str,
        target_language: str,
        source_texts: Sequence[str],
    ) -> bool:
        """Atomically consume a candidate pass after a provider returned a result."""

        if not resolved.persists_terms or resolved.scope_id is None:
            return False
        return await asyncio.to_thread(
            self._record_successful_candidate_analysis_sync,
            resolved.scope_id,
            _stored_chapter_key(chapter_key),
            target_language,
            _hash("\u001e".join(normalize_term(text) for text in source_texts)),
        )

    def _record_successful_candidate_analysis_sync(
        self,
        scope_id: str,
        chapter_key: str,
        target_language: str,
        sample_key: str,
    ) -> bool:
        connection = self._connect()
        try:
            connection.execute("BEGIN IMMEDIATE")
            connection.execute(
                """
                DELETE FROM glossary_analysis_runs
                WHERE julianday(created_at) < julianday('now', ?)
                """,
                (f"-{CANDIDATE_ANALYSIS_TTL_DAYS} days",),
            )
            existing = connection.execute(
                """
                SELECT analysis_count, last_sample_key
                FROM glossary_analysis_runs
                WHERE scope_id = ? AND chapter_key = ? AND target_language = ?
                """,
                (scope_id, chapter_key, target_language),
            ).fetchone()
            if existing is None:
                connection.execute(
                    """
                    INSERT INTO glossary_analysis_runs (
                        scope_id, chapter_key, target_language, analysis_count, last_sample_key
                    ) VALUES (?, ?, ?, 1, ?)
                    """,
                    (scope_id, chapter_key, target_language, sample_key),
                )
                connection.commit()
                return True
            if (
                str(existing["last_sample_key"] or "") == sample_key
                or int(existing["analysis_count"])
                >= MAX_CANDIDATE_ANALYSES_PER_CHAPTER
            ):
                connection.commit()
                return False
            connection.execute(
                """
                UPDATE glossary_analysis_runs
                SET analysis_count = analysis_count + 1, last_sample_key = ?
                WHERE scope_id = ? AND chapter_key = ? AND target_language = ?
                """,
                (sample_key, scope_id, chapter_key, target_language),
            )
            connection.commit()
            return True
        except BaseException:
            if connection.in_transaction:
                connection.rollback()
            raise
        finally:
            connection.close()

    async def claim_candidate_analysis(
        self,
        resolved: ResolvedTranslationContext,
        chapter_key: str,
        target_language: str,
        source_texts: Sequence[str],
    ) -> bool:
        """Compatibility wrapper for callers deciding whether to request analysis."""

        return await self.should_collect_candidate_analysis(
            resolved,
            chapter_key,
            target_language,
            source_texts,
        )

    async def record_candidates(
        self,
        resolved: ResolvedTranslationContext,
        target_language: str,
        candidates: Iterable[GlossaryCandidate],
        source_texts: Sequence[str],
        translated_texts: Sequence[str],
        chapter_key: str,
    ) -> int:
        candidate_tuple = tuple(candidates)
        if not resolved.persists_terms or not candidate_tuple:
            return resolved.glossary_version
        return await asyncio.to_thread(
            self._record_candidates_sync,
            resolved.scope_id,
            target_language,
            candidate_tuple,
            tuple(source_texts),
            tuple(translated_texts),
            _stored_chapter_key(chapter_key),
            resolved.glossary_version,
        )

    def _record_candidates_sync(
        self,
        scope_id: str | None,
        target_language: str,
        candidates: tuple[GlossaryCandidate, ...],
        source_texts: tuple[str, ...],
        translated_texts: tuple[str, ...],
        chapter_key: str,
        fallback_version: int,
    ) -> int:
        if scope_id is None or not candidates:
            return fallback_version
        normalized_sources = tuple(normalize_term(text) for text in source_texts)
        normalized_translations = tuple(
            normalize_term(text) for text in translated_texts
        )
        aligned_texts = tuple(
            zip(normalized_sources, normalized_translations, strict=True)
        )
        connection = self._connect()
        try:
            _scope_row(connection, scope_id)
            connection.execute(
                """
                DELETE FROM glossary_terms
                WHERE status = 'candidate'
                  AND julianday(updated_at) < julianday('now', ?)
                """,
                (f"-{CANDIDATE_TTL_DAYS} days",),
            )
            version_changed = False
            seen_sources: set[str] = set()
            for candidate in candidates:
                source_term = candidate.source_term.strip()
                target_term = candidate.target_term.strip()
                source_normalized = normalize_term(source_term)
                target_normalized = normalize_term(target_term)
                term_type = normalize_term_type(candidate.term_type)
                # Unreviewed identity pairs consume storage and prompt budget
                # without adding a translation decision. Translators can still
                # lock one explicitly through the glossary API when needed.
                if source_normalized == target_normalized:
                    continue
                if (
                    not source_normalized
                    or not target_normalized
                    or source_normalized in seen_sources
                    or term_type not in _AUTO_CONFIRMABLE_TYPES
                    or not any(
                        term_occurs_in_text(source_normalized, source_text)
                        and term_occurs_in_text(target_normalized, translated_text)
                        for source_text, translated_text in aligned_texts
                    )
                ):
                    continue
                seen_sources.add(source_normalized)
                existing = connection.execute(
                    """
                    SELECT * FROM glossary_terms
                    WHERE scope_id = ? AND source_normalized = ? AND target_language = ?
                    """,
                    (scope_id, source_normalized, target_language),
                ).fetchone()
                if existing is None:
                    connection.execute(
                        """
                        INSERT INTO glossary_terms (
                            scope_id, source_term, source_normalized, target_language,
                            target_term, target_normalized, term_type, status, confidence,
                            occurrence_count, first_chapter_key, last_chapter_key
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, 'candidate', ?, 1, ?, ?)
                        """,
                        (
                            scope_id,
                            source_term,
                            source_normalized,
                            target_language,
                            target_term,
                            target_normalized,
                            term_type,
                            candidate.confidence,
                            chapter_key,
                            chapter_key,
                        ),
                    )
                    continue

                status = str(existing["status"])
                if status in _ACTIVE_STATUSES or status == GlossaryTermStatus.REJECTED.value:
                    continue
                same_target = str(existing["target_normalized"]) == target_normalized
                if not same_target:
                    # Preserve the most confident unresolved proposal, but never
                    # promote a term whose suggested translation is unstable.
                    if candidate.confidence > float(existing["confidence"]):
                        connection.execute(
                            """
                            UPDATE glossary_terms
                            SET source_term = ?, target_term = ?, target_normalized = ?,
                                term_type = ?, confidence = ?, occurrence_count = 1,
                                first_chapter_key = ?, last_chapter_key = ?,
                                updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                            WHERE id = ?
                            """,
                            (
                                source_term,
                                target_term,
                                target_normalized,
                                term_type,
                                candidate.confidence,
                                chapter_key,
                                chapter_key,
                                int(existing["id"]),
                            ),
                        )
                    continue

                previous_confidence = float(existing["confidence"])
                is_new_chapter = (
                    str(existing["last_chapter_key"] or "") != chapter_key
                )
                occurrences = int(existing["occurrence_count"]) + int(is_new_chapter)
                confidence = max(previous_confidence, candidate.confidence)
                new_status = GlossaryTermStatus.CANDIDATE.value
                if (
                    is_new_chapter
                    and occurrences >= 2
                    and previous_confidence >= AUTO_CONFIRM_MIN_CONFIDENCE
                    and candidate.confidence >= AUTO_CONFIRM_MIN_CONFIDENCE
                ):
                    new_status = GlossaryTermStatus.CONFIRMED.value
                    version_changed = True
                connection.execute(
                    """
                    UPDATE glossary_terms
                    SET source_term = ?, term_type = ?, confidence = ?,
                        occurrence_count = ?, last_chapter_key = ?, status = ?,
                        updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
                    WHERE id = ?
                    """,
                    (
                        source_term,
                        term_type,
                        confidence,
                        occurrences,
                        chapter_key,
                        new_status,
                        int(existing["id"]),
                    ),
                )
            if version_changed:
                version = _increment_glossary_version(connection, scope_id)
            else:
                version = int(_scope_row(connection, scope_id)["glossary_version"])
            connection.commit()
            return version
        finally:
            connection.close()


def normalize_term(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).casefold().split())


def glossary_fingerprint(terms: Iterable[GlossaryTerm], source_text: str) -> str:
    """Hash the prompt-visible glossary terms that occur in one source segment.

    Returns an empty string when no term occurs, so segments without glossary
    terms keep their cache key when the scope glossary changes. Terms that only
    occur in other segments of the same batch are ignored: they reach the
    prompt but do not change this segment's translation.
    """

    normalized_text = normalize_term(source_text)
    relevant = sorted(
        {
            (term.source_term, term.target_term, term.term_type, term.status.value)
            for term in terms
            if term_occurs_in_text(normalize_term(term.source_term), normalized_text)
        }
    )
    if not relevant:
        return ""
    canonical = json.dumps(relevant, ensure_ascii=False, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def term_occurs_in_text(term: str, text: str) -> bool:
    """Match normalized terms without turning short Latin names into substrings."""

    return term_occurrence_count(term, text) > 0


def term_occurrence_count(term: str, text: str) -> int:
    """Count normalized term matches using the same boundary rules as injection."""

    if not term:
        return 0
    occurrences = 0
    start = text.find(term)
    while start != -1:
        end = start + len(term)
        left_ok = start == 0 or not _is_ascii_identifier_character(text[start - 1])
        right_ok = end == len(text) or not _is_ascii_identifier_character(text[end])
        if (
            (not _is_ascii_identifier_character(term[0]) or left_ok)
            and (not _is_ascii_identifier_character(term[-1]) or right_ok)
        ):
            occurrences += 1
        start = text.find(term, start + 1)
    return occurrences


def _is_ascii_identifier_character(value: str) -> bool:
    return value.isascii() and (value.isalnum() or value == "_")


def normalize_term_type(value: str) -> str:
    normalized = normalize_term(value)
    normalized = re.sub(r"[^a-z_]", "", normalized)
    return normalized or "term"


def _resolve_content_type(
    context: TranslationContext,
) -> tuple[TranslationContentType, float]:
    if context.content_type is not TranslationContentType.AUTO:
        return context.content_type, 1.0
    if _looks_like_novel(context.title, context.source_url):
        return TranslationContentType.NOVEL, 0.9
    return TranslationContentType.GENERIC, 1.0


def _resolve_retention(
    context: TranslationContext,
    content_type: TranslationContentType,
) -> RetentionPolicy:
    if context.retention is not RetentionPolicy.AUTO:
        return context.retention
    if context.scope_id is not None or content_type in _AUTO_PERSISTENT_TYPES:
        return RetentionPolicy.SCOPE
    return RetentionPolicy.SESSION


def _session_context(
    content_type: TranslationContentType,
    confidence: float = 1.0,
) -> ResolvedTranslationContext:
    return ResolvedTranslationContext(
        scope_id=None,
        content_type=content_type,
        retention=RetentionPolicy.SESSION,
        confidence=confidence,
        glossary_version=0,
    )


def _session_context_if_not_persisted(
    context: TranslationContext | None,
) -> ResolvedTranslationContext | None:
    if context is None:
        return _session_context(TranslationContentType.GENERIC)
    content_type, confidence = _resolve_content_type(context)
    retention = _resolve_retention(context, content_type)
    if retention is RetentionPolicy.SESSION:
        return _session_context(content_type, confidence)
    if _scope_identity(context, content_type) is None:
        return _session_context(content_type, confidence)
    return None


def _scope_identity(
    context: TranslationContext,
    content_type: TranslationContentType,
) -> str | None:
    if context.scope_id is not None:
        return f"explicit:{context.scope_id}"
    title = _base_title(context.title)
    if content_type is TranslationContentType.NOVEL:
        work_identity = _novel_work_identity(context.source_url)
        if not title or work_identity is None:
            # A chapter-looking title without a stable work identifier is not
            # enough evidence to share terminology beyond this request.
            return None
        return "|".join(
            (
                content_type.value,
                _source_origin(context.source_url) or "",
                normalize_term(title),
                normalize_term(context.author or ""),
                work_identity,
            )
        )

    document_identity = _source_document_identity(context.source_url)
    if document_identity is None:
        # Non-novel profiles must provide either a source document identity or
        # an explicit scopeId; title-only persistence can mix unrelated files.
        return None
    # Non-novel terminology is document-scoped by default. A caller that
    # intentionally wants multiple files to share terms supplies scopeId.
    return "|".join((content_type.value, "document", document_identity))


def _generated_scope_id(content_type: TranslationContentType, identity: str) -> str:
    return f"{content_type.value}:{_hash(identity)[:24]}"


def _hash(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def _stored_chapter_key(chapter_key: str) -> str:
    """Keep candidate evidence linkable without retaining caller-supplied URLs."""

    return f"sha256:{_hash(chapter_key)}"


def _source_origin(source_url: str | None) -> str | None:
    if source_url is None:
        return None
    try:
        parsed = urlsplit(source_url)
        port = parsed.port
    except ValueError:
        return None
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.hostname:
        return None
    scheme = parsed.scheme.lower()
    host = parsed.hostname.lower()
    authority = f"[{host}]" if ":" in host else host
    if port is not None and port != (443 if scheme == "https" else 80):
        authority = f"{authority}:{port}"
    return f"{scheme}://{authority}"


def _source_document_identity(source_url: str | None) -> str | None:
    if source_url is None:
        return None
    try:
        parsed = urlsplit(source_url)
        port = parsed.port
    except ValueError:
        return None
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.hostname:
        return None
    scheme = parsed.scheme.lower()
    host = parsed.hostname.lower()
    authority = f"[{host}]" if ":" in host else host
    if port is not None and port != (443 if scheme == "https" else 80):
        authority = f"{authority}:{port}"
    return f"{scheme}://{authority}{parsed.path or '/'}"


def _novel_work_identity(source_url: str | None) -> str | None:
    if source_url is None:
        return None
    try:
        parsed = urlsplit(source_url)
    except ValueError:
        return None
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.hostname:
        return None

    for key, value in parse_qsl(parsed.query, keep_blank_values=False):
        normalized_key = re.sub(r"[^a-z0-9]", "", normalize_term(key))
        normalized_value = normalize_term(unquote(value))
        if normalized_key in _NOVEL_IDENTIFIER_QUERY_KEYS and normalized_value:
            return f"id:{normalized_key}:{normalized_value}"

    segments = [
        normalize_term(unquote(segment))
        for segment in parsed.path.split("/")
        if normalize_term(unquote(segment))
    ]
    for index, segment in enumerate(segments):
        if _NOVEL_CHAPTER_PATH_SEGMENT_PATTERN.fullmatch(segment):
            if index:
                return "path:" + "/".join(segments[:index])
            break
    if (
        len(segments) >= 2
        and _NUMERIC_CHAPTER_PATH_SEGMENT_PATTERN.fullmatch(segments[-1])
    ):
        return "path:" + "/".join(segments[:-1])
    if segments:
        # A site without an identifiable chapter segment still receives a
        # collision-resistant, opaque identity. Callers can supply scopeId for
        # non-standard URL layouts that need cross-chapter continuity.
        return "path:" + "/".join(segments)
    return None


def _display_name(
    context: TranslationContext,
    content_type: TranslationContentType,
) -> str:
    return _base_title(context.title) or f"{content_type.value} scope"


def _base_title(title: str | None) -> str:
    if title is None:
        return ""
    normalized = " ".join(unicodedata.normalize("NFKC", title).split())
    return _CHAPTER_TITLE_PATTERN.sub("", normalized).strip(" -|｜—–:：")


def _looks_like_novel(title: str | None, source_url: str | None) -> bool:
    if title is not None and _CHAPTER_MARKER_PATTERN.search(title):
        return bool(_base_title(title))
    if source_url is not None and _base_title(title):
        try:
            parsed = urlsplit(source_url)
        except ValueError:
            return False
        host = (parsed.hostname or "").lower()
        if host in _KNOWN_NOVEL_HOSTS:
            segments = [
                segment for segment in parsed.path.split("/") if segment.strip()
            ]
            if len(segments) >= 2:
                return True
    return False


def _scope_row(connection: sqlite3.Connection, scope_id: str) -> sqlite3.Row:
    row = connection.execute(
        "SELECT * FROM translation_scopes WHERE scope_id = ?",
        (scope_id,),
    ).fetchone()
    if row is None:
        raise GlossaryStoreError(404, "scope_not_found", "The requested scope does not exist")
    return row


def _increment_glossary_version(connection: sqlite3.Connection, scope_id: str) -> int:
    connection.execute(
        """
        UPDATE translation_scopes
        SET glossary_version = glossary_version + 1,
            updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
        WHERE scope_id = ?
        """,
        (scope_id,),
    )
    return int(_scope_row(connection, scope_id)["glossary_version"])


def _term_from_row(row: sqlite3.Row) -> GlossaryTerm:
    return GlossaryTerm(
        id=int(row["id"]),
        scope_id=str(row["scope_id"]),
        source_term=str(row["source_term"]),
        target_term=str(row["target_term"]),
        target_language=str(row["target_language"]),
        term_type=str(row["term_type"]),
        status=GlossaryTermStatus(str(row["status"])),
        confidence=float(row["confidence"]),
        occurrence_count=int(row["occurrence_count"]),
    )
