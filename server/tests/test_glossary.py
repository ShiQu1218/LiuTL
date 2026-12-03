from __future__ import annotations

import asyncio
import json
import sqlite3
from pathlib import Path
from typing import Any

import httpx
from cryptography.fernet import Fernet
from fastapi.testclient import TestClient

from app.cache import build_cache_namespace
from app.config import Settings
from app.glossary import (
    MAX_GLOSSARY_TERMS_PER_REQUEST,
    GlossaryCandidate,
    GlossaryTerm,
    GlossaryTermStatus,
    glossary_fingerprint,
    term_occurs_in_text,
)
from app.main import create_app
from app.models import TranslationContext


def make_settings(tmp_path: Path, **overrides: Any) -> Settings:
    values: dict[str, Any] = {
        "sqlite_path": tmp_path / "translations.db",
        "lm_studio_base_url": "http://lm-studio.test/v1",
        "translation_model": "qwen3.5-9b",
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def translation_transport(
    requests: list[dict[str, Any]],
    *,
    candidates: list[dict[str, Any]] | None = None,
) -> httpx.MockTransport:
    async def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1/models":
            return httpx.Response(200, json={"data": [{"id": "qwen3.5-9b"}]})
        assert request.url.path == "/v1/chat/completions"
        body = json.loads(request.content)
        requests.append(body)
        prompt = json.loads(body["messages"][-1]["content"])
        schema = body["response_format"]["json_schema"]["schema"]
        candidate_target = (
            candidates[0]["target"]
            if candidates is not None and "termCandidates" in schema["properties"]
            else None
        )
        response: dict[str, Any] = {
            "translations": [
                {
                    "id": item["id"],
                    "text": candidate_target or f"譯文：{item['text']}",
                }
                for item in prompt["items"]
            ]
        }
        if candidates is not None and "termCandidates" in schema["properties"]:
            response["termCandidates"] = candidates
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {"content": json.dumps(response, ensure_ascii=False)},
                    }
                ]
            },
        )

    return httpx.MockTransport(handler)


def novel_context(title: str, chapter: int) -> dict[str, Any]:
    return {
        "contentType": "auto",
        "sourceUrl": f"https://novel.example/books/skyline/chapter/{chapter}?reader=1",
        "title": title,
    }


def translation_payload(
    *,
    chapter_key: str,
    context: dict[str, Any],
    text: str = "Aria entered the city.",
) -> dict[str, Any]:
    return {
        "chapterKey": chapter_key,
        "sourceLanguage": "en",
        "targetLanguage": "zh-Hant-TW",
        "context": context,
        "items": [{"id": "p-1", "text": text}],
    }


def test_novel_scope_uses_title_and_origin_without_persisting_full_source_url(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    first_context = novel_context("Skyline — Chapter 1", 1)
    second_context = novel_context("Skyline — Chapter 2", 2)
    same_title_other_source = {
        **novel_context("Skyline — Chapter 1", 1),
        "sourceUrl": "https://other-novel.example/books/skyline/chapter/1",
    }
    same_title_same_source_other_work = {
        **novel_context("Skyline — Chapter 1", 1),
        "sourceUrl": "https://novel.example/books/skyline-redux/chapter/1?reader=1",
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        first = client.post("/v1/contexts/resolve", json={"context": first_context})
        second = client.post("/v1/contexts/resolve", json={"context": second_context})
        other_source = client.post(
            "/v1/contexts/resolve",
            json={"context": same_title_other_source},
        )
        other_work = client.post(
            "/v1/contexts/resolve",
            json={"context": same_title_same_source_other_work},
        )

    assert first.status_code == 200
    assert second.status_code == 200
    assert other_source.status_code == 200
    assert other_work.status_code == 200
    assert first.json() == {
        "scopeId": second.json()["scopeId"],
        "contentType": "novel",
        "retention": "scope",
        "confidence": 0.9,
        "glossaryVersion": 0,
    }
    assert first.json()["scopeId"].startswith("novel:")
    assert first.json()["scopeId"] != other_source.json()["scopeId"]
    assert first.json()["scopeId"] != other_work.json()["scopeId"]

    connection = sqlite3.connect(make_settings(tmp_path).sqlite_path)
    try:
        stored = connection.execute(
            "SELECT display_name, source_origin, identity_hash FROM translation_scopes"
        ).fetchall()
    finally:
        connection.close()
    assert ("Skyline", "https://novel.example") in [row[:2] for row in stored]
    assert all(len(str(row[2])) == 64 for row in stored)
    assert all("chapter" not in str(row[2]) for row in stored)
    assert all("reader=1" not in str(row[2]) for row in stored)


def test_glossary_fingerprint_covers_only_terms_in_the_segment() -> None:
    def term(term_id: int, source: str, target: str) -> GlossaryTerm:
        return GlossaryTerm(
            id=term_id,
            scope_id="scope",
            source_term=source,
            target_term=target,
            target_language="zh-Hant-TW",
            term_type="person",
            status=GlossaryTermStatus.CONFIRMED,
            confidence=1.0,
            occurrence_count=1,
        )

    aria = term(1, "Aria", "艾莉亞")
    borin = term(2, "Borin", "博林")
    text = "Aria entered the city."

    assert glossary_fingerprint([borin], text) == ""
    assert glossary_fingerprint([term(3, "Ari", "艾莉")], text) == ""
    assert glossary_fingerprint([aria, borin], text) == glossary_fingerprint(
        [borin, aria], text
    )
    assert glossary_fingerprint([aria, borin], text) == glossary_fingerprint([aria], text)
    assert glossary_fingerprint([aria], text) != glossary_fingerprint(
        [term(1, "Aria", "愛麗亞")], text
    )


def test_term_matching_uses_boundaries_for_latin_names() -> None:
    assert term_occurs_in_text("aria", "aria entered the city")
    assert not term_occurs_in_text("ann", "a banner was raised")
    assert term_occurs_in_text("艾莉亞", "艾莉亞進入城市")


def test_confirmed_glossary_is_injected_and_invalidates_scope_cache(
    tmp_path: Path,
) -> None:
    requests: list[dict[str, Any]] = []
    settings = make_settings(tmp_path)
    app = create_app(settings, lm_transport=translation_transport(requests))
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        resolved = client.post("/v1/contexts/resolve", json={"context": context})
        scope_id = resolved.json()["scopeId"]
        saved = client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Aria",
                "targetTerm": "艾莉亞",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "locked",
            },
        )
        payload = translation_payload(
            chapter_key="chapter-one",
            context=context,
        )
        first = client.post("/v1/translate", json=payload)
        second = client.post("/v1/translate", json=payload)
        revised = client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Aria",
                "targetTerm": "阿莉亞",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "locked",
            },
        )
        third = client.post("/v1/translate", json=payload)

    assert saved.status_code == 200
    assert saved.json()["glossaryVersion"] == 1
    assert first.status_code == 200
    assert first.json()["cacheNamespace"] == build_cache_namespace(
        "qwen3.5-9b",
        "2",
        translation_context_key=f"scope:{scope_id}",
        glossary_version=1,
    )
    assert first.json()["translations"][0]["cached"] is False
    assert second.json()["translations"][0]["cached"] is True
    assert "\"source\":\"Aria\",\"target\":\"艾莉亞\"" in requests[0]["messages"][0]["content"]
    assert revised.json()["glossaryVersion"] == 2
    assert third.json()["translations"][0]["cached"] is False
    assert "\"source\":\"Aria\",\"target\":\"阿莉亞\"" in requests[1]["messages"][0]["content"]
    assert len(requests) == 2


def test_unrelated_glossary_change_keeps_existing_chapter_cache(
    tmp_path: Path,
) -> None:
    requests: list[dict[str, Any]] = []
    app = create_app(make_settings(tmp_path), lm_transport=translation_transport(requests))
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": context},
        ).json()["scopeId"]
        client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Aria",
                "targetTerm": "艾莉亞",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "locked",
            },
        )
        payload = translation_payload(chapter_key="chapter-one", context=context)
        plain_payload = translation_payload(
            chapter_key="chapter-one",
            context=context,
            text="The rain kept falling.",
        )
        first = client.post("/v1/translate", json=payload)
        plain_first = client.post("/v1/translate", json=plain_payload)
        unrelated = client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Borin",
                "targetTerm": "博林",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "confirmed",
            },
        )
        second = client.post("/v1/translate", json=payload)
        plain_second = client.post("/v1/translate", json=plain_payload)

    assert unrelated.json()["glossaryVersion"] == 2
    assert plain_first.json()["translations"][0]["cached"] is False
    assert second.json()["translations"][0]["cached"] is True
    assert plain_second.json()["translations"][0]["cached"] is True
    # The app namespace still moves so the phone refetches, but the server
    # answers unaffected segments from its cache without a model call.
    assert second.json()["cacheNamespace"] != first.json()["cacheNamespace"]
    assert len(requests) == 2


def test_active_source_term_rendering_change_invalidates_scope_version(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": context},
        ).json()["scopeId"]
        first = client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Aria",
                "targetTerm": "艾莉亞",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "locked",
            },
        )
        second = client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "ARIA",
                "targetTerm": "艾莉亞",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "locked",
            },
        )

    assert first.status_code == 200
    assert second.status_code == 200
    assert first.json()["glossaryVersion"] == 1
    assert second.json()["glossaryVersion"] == 2
    assert second.json()["terms"][0]["sourceTerm"] == "ARIA"


def test_context_snapshot_returns_matched_terms_at_its_cache_version(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": context},
        ).json()["scopeId"]
        saved = client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Aria",
                "targetTerm": "艾莉亞",
                "targetLanguage": "zh-Hant-TW",
                "termType": "person",
                "status": "locked",
            },
        )
        resolved, terms = asyncio.run(
            app.state.glossary.resolve_context_and_matching_terms(
                TranslationContext.model_validate(context),
                "zh-Hant-TW",
                ["Aria entered the city."],
            )
        )

    assert saved.status_code == 200
    assert resolved.glossary_version == saved.json()["glossaryVersion"]
    assert [(term.source_term, term.target_term) for term in terms] == [
        ("Aria", "艾莉亞")
    ]


def test_translation_prompt_injects_only_terms_present_in_the_current_batch(
    tmp_path: Path,
) -> None:
    requests: list[dict[str, Any]] = []
    app = create_app(
        make_settings(tmp_path),
        lm_transport=translation_transport(requests),
    )
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": context},
        ).json()["scopeId"]
        for source, target in (("Aria", "艾莉亞"), ("Bram", "布蘭")):
            saved = client.put(
                f"/v1/contexts/{scope_id}/glossary/terms",
                json={
                    "sourceTerm": source,
                    "targetTerm": target,
                    "targetLanguage": "zh-Hant-TW",
                    "termType": "person",
                    "status": "locked",
                },
            )
            assert saved.status_code == 200
        translated = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-one",
                context=context,
                text="Aria entered the city.",
            ),
        )

    assert translated.status_code == 200
    system_prompt = requests[0]["messages"][0]["content"]
    assert '"source":"Aria","target":"艾莉亞"' in system_prompt
    assert '"source":"Bram","target":"布蘭"' not in system_prompt


def test_glossary_overflow_keeps_a_frequent_short_term(tmp_path: Path) -> None:
    requests: list[dict[str, Any]] = []
    app = create_app(
        make_settings(tmp_path),
        lm_transport=translation_transport(requests),
    )
    context = novel_context("Skyline — Chapter 1", 1)
    long_terms = [
        (f"LongName{index:02d}", f"長名{index:02d}")
        for index in range(MAX_GLOSSARY_TERMS_PER_REQUEST)
    ]

    with TestClient(app, base_url="http://127.0.0.1") as client:
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": context},
        ).json()["scopeId"]
        for source, target in [*long_terms, ("Ari", "亞里")]:
            saved = client.put(
                f"/v1/contexts/{scope_id}/glossary/terms",
                json={
                    "sourceTerm": source,
                    "targetTerm": target,
                    "targetLanguage": "zh-Hant-TW",
                    "termType": "person",
                    "status": "confirmed",
                },
            )
            assert saved.status_code == 200
        translated = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-one",
                context=context,
                text=" ".join(
                    [*(source for source, _ in long_terms), *("Ari" for _ in range(8))]
                ),
            ),
        )

    assert translated.status_code == 200
    system_prompt = requests[0]["messages"][0]["content"]
    assert system_prompt.count('"source":') == MAX_GLOSSARY_TERMS_PER_REQUEST
    assert '"source":"Ari","target":"亞里"' in system_prompt


def test_unreviewed_candidates_require_non_identity_aligned_pairs(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1"):
        resolved = asyncio.run(
            app.state.glossary.resolve_context(
                TranslationContext.model_validate(context)
            )
        )
        version = asyncio.run(
            app.state.glossary.record_candidates(
                resolved,
                "zh-Hant-TW",
                [
                    GlossaryCandidate("Aria", "Aria", "person", 0.99),
                    GlossaryCandidate("Bram", "布蘭", "person", 0.99),
                ],
                ["Aria met Bram.", "Someone entered the city."],
                ["Aria 與人會面。", "布蘭進入城市。"],
                "chapter-one",
            )
        )
        _, terms = asyncio.run(
            app.state.glossary.list_terms(resolved.scope_id, "zh-Hant-TW")
        )

    assert version == 0
    assert terms == []


def test_repeated_high_confidence_model_candidate_becomes_confirmed(
    tmp_path: Path,
) -> None:
    requests: list[dict[str, Any]] = []
    candidates = [
        {
            "source": "Aria",
            "target": "艾莉亞",
            "type": "person",
            "confidence": 0.99,
        }
    ]
    app = create_app(
        make_settings(tmp_path),
        lm_transport=translation_transport(requests, candidates=candidates),
    )
    first_context = novel_context("Skyline — Chapter 1", 1)
    second_context = novel_context("Skyline — Chapter 2", 2)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        first = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-one",
                context=first_context,
            ),
        )
        second = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-two",
                context=second_context,
            ),
        )
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": first_context},
        ).json()["scopeId"]
        terms = client.get(
            f"/v1/contexts/{scope_id}/glossary?targetLanguage=zh-Hant-TW"
        )

    assert first.status_code == 200
    assert second.status_code == 200
    assert terms.status_code == 200
    assert terms.json()["glossaryVersion"] == 1
    assert terms.json()["terms"] == [
        {
            "id": terms.json()["terms"][0]["id"],
            "sourceTerm": "Aria",
            "targetTerm": "艾莉亞",
            "targetLanguage": "zh-Hant-TW",
            "termType": "person",
            "status": "confirmed",
            "confidence": 0.99,
            "occurrenceCount": 2,
        }
    ]
    assert len(requests) == 2


def test_auto_confirmation_requires_high_confidence_in_distinct_chapters(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    context = novel_context("Skyline — Chapter 1", 1)
    high_confidence = GlossaryCandidate("Aria", "艾莉亞", "person", 0.99)
    low_confidence = GlossaryCandidate("Aria", "艾莉亞", "person", 0.4)

    def record(candidate: GlossaryCandidate, chapter_key: str) -> None:
        asyncio.run(
            app.state.glossary.record_candidates(
                resolved,
                "zh-Hant-TW",
                [candidate],
                ["Aria entered the city."],
                ["艾莉亞進入城市。"],
                chapter_key,
            )
        )

    with TestClient(app, base_url="http://127.0.0.1"):
        resolved = asyncio.run(
            app.state.glossary.resolve_context(
                TranslationContext.model_validate(context)
            )
        )
        record(high_confidence, "chapter-one")
        record(high_confidence, "chapter-one")
        _, same_chapter_terms = asyncio.run(
            app.state.glossary.list_terms(resolved.scope_id, "zh-Hant-TW")
        )
        record(low_confidence, "chapter-two")
        low_evidence_version, low_evidence_terms = asyncio.run(
            app.state.glossary.list_terms(resolved.scope_id, "zh-Hant-TW")
        )
        record(high_confidence, "chapter-three")
        confirmed_version, confirmed_terms = asyncio.run(
            app.state.glossary.list_terms(resolved.scope_id, "zh-Hant-TW")
        )

    assert same_chapter_terms[0].status.value == "candidate"
    assert same_chapter_terms[0].occurrence_count == 1
    assert low_evidence_version == 0
    assert low_evidence_terms[0].status.value == "candidate"
    assert low_evidence_terms[0].occurrence_count == 2
    assert confirmed_version == 1
    assert confirmed_terms[0].status.value == "confirmed"
    assert confirmed_terms[0].occurrence_count == 3


def test_candidate_evidence_hashes_caller_supplied_chapter_keys(tmp_path: Path) -> None:
    requests: list[dict[str, Any]] = []
    app = create_app(
        make_settings(tmp_path),
        lm_transport=translation_transport(
            requests,
            candidates=[
                {
                    "source": "Aria",
                    "target": "艾莉亞",
                    "type": "person",
                    "confidence": 0.99,
                }
            ],
        ),
    )
    raw_chapter_key = "https://novel.example/skyline/chapter/1?reader_token=private"

    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key=raw_chapter_key,
                context=novel_context("Skyline — Chapter 1", 1),
            ),
        )

    assert response.status_code == 200
    connection = sqlite3.connect(make_settings(tmp_path).sqlite_path)
    try:
        glossary_chapter_key = connection.execute(
            "SELECT first_chapter_key FROM glossary_terms"
        ).fetchone()[0]
        analysis_chapter_key = connection.execute(
            "SELECT chapter_key FROM glossary_analysis_runs"
        ).fetchone()[0]
    finally:
        connection.close()
    assert glossary_chapter_key.startswith("sha256:")
    assert analysis_chapter_key.startswith("sha256:")
    assert raw_chapter_key not in {glossary_chapter_key, analysis_chapter_key}


def test_candidate_analysis_is_bounded_per_chapter_to_limit_translation_overhead(
    tmp_path: Path,
) -> None:
    requests: list[dict[str, Any]] = []
    app = create_app(
        make_settings(tmp_path),
        lm_transport=translation_transport(
            requests,
            candidates=[
                {
                    "source": "Aria",
                    "target": "艾莉亞",
                    "type": "person",
                    "confidence": 0.99,
                }
            ],
        ),
    )
    context = novel_context("Skyline — Chapter 1", 1)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        first = client.post(
            "/v1/translate",
            json=translation_payload(chapter_key="chapter-one", context=context),
        )
        second = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-one",
                context=context,
                text="Aria waited at the gate.",
            ),
        )
        third = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-one",
                context=context,
                text="Aria entered the archive.",
            ),
        )
        fourth = client.post(
            "/v1/translate",
            json=translation_payload(
                chapter_key="chapter-one",
                context=context,
                text="Aria crossed the bridge.",
            ),
        )

    assert first.status_code == 200
    assert second.status_code == 200
    assert third.status_code == 200
    assert fourth.status_code == 200
    first_schema = requests[0]["response_format"]["json_schema"]["schema"]
    second_schema = requests[1]["response_format"]["json_schema"]["schema"]
    third_schema = requests[2]["response_format"]["json_schema"]["schema"]
    fourth_schema = requests[3]["response_format"]["json_schema"]["schema"]
    assert "termCandidates" in first_schema["properties"]
    assert "termCandidates" in second_schema["properties"]
    assert "termCandidates" in third_schema["properties"]
    assert "termCandidates" not in fourth_schema["properties"]


def test_failed_model_translation_does_not_spend_candidate_analysis_retry(
    tmp_path: Path,
) -> None:
    requests: list[dict[str, Any]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1/models":
            return httpx.Response(200, json={"data": [{"id": "qwen3.5-9b"}]})
        assert request.url.path == "/v1/chat/completions"
        body = json.loads(request.content)
        requests.append(body)
        if len(requests) == 1:
            return httpx.Response(503, json={"error": {"message": "busy"}})
        prompt = json.loads(body["messages"][-1]["content"])
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": json.dumps(
                                {
                                    "translations": [
                                        {
                                            "id": item["id"],
                                            "text": f"譯文：{item['text']}",
                                        }
                                        for item in prompt["items"]
                                    ],
                                    "termCandidates": [],
                                },
                                ensure_ascii=False,
                            )
                        },
                    }
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path),
        lm_transport=httpx.MockTransport(handler),
    )
    context = novel_context("Skyline — Chapter 1", 1)
    payload = translation_payload(chapter_key="chapter-one", context=context)

    with TestClient(app, base_url="http://127.0.0.1") as client:
        failed = client.post("/v1/translate", json=payload)
        retried = client.post("/v1/translate", json=payload)

    assert failed.status_code == 503
    assert retried.status_code == 200
    assert len(requests) == 2
    assert all(
        "termCandidates" in request["response_format"]["json_schema"]["schema"]["properties"]
        for request in requests
    )


def test_cloud_translation_receives_the_same_scope_glossary(tmp_path: Path) -> None:
    external_requests: list[dict[str, Any]] = []

    async def cloud_handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1/responses"
        body = json.loads(request.content)
        external_requests.append(body)
        assert "\"source\":\"Aria\",\"target\":\"艾莉亞\"" in body["instructions"]
        assert "termCandidates" in body["text"]["format"]["schema"]["properties"]
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {
                        "translations": [{"id": "segment-0", "text": "雲端譯文"}],
                        "termCandidates": [],
                    },
                    ensure_ascii=False,
                )
            },
        )

    settings = make_settings(
        tmp_path,
        api_bearer_token="gateway-token",
        credential_encryption_key=Fernet.generate_key().decode("ascii"),
    )
    app = create_app(
        settings,
        cloud_transport=httpx.MockTransport(cloud_handler),
    )
    context = novel_context("Skyline — Chapter 1", 1)
    headers = {"Authorization": "Bearer gateway-token"}

    with TestClient(app, base_url="http://127.0.0.1") as client:
        scope_id = client.post(
            "/v1/contexts/resolve",
            json={"context": context},
            headers=headers,
        ).json()["scopeId"]
        client.put(
            f"/v1/contexts/{scope_id}/glossary/terms",
            json={
                "sourceTerm": "Aria",
                "targetTerm": "艾莉亞",
                "termType": "person",
                "status": "confirmed",
            },
            headers=headers,
        )
        client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        response = client.post(
            "/v1/translate",
            json={
                **translation_payload(chapter_key="cloud-one", context=context),
                "provider": "openai",
                "model": "gpt-5.6-luna",
            },
            headers=headers,
        )

    assert response.status_code == 200
    assert response.json()["translations"][0]["text"] == "雲端譯文"
    assert len(external_requests) == 1


def test_generic_auto_context_stays_session_only(tmp_path: Path) -> None:
    app = create_app(make_settings(tmp_path))
    context = {
        "contentType": "auto",
        "sourceUrl": "https://docs.example/guides/install",
        "title": "Installation guide",
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        resolved = client.post("/v1/contexts/resolve", json={"context": context})

    assert resolved.status_code == 200
    assert resolved.json() == {
        "scopeId": None,
        "contentType": "generic",
        "retention": "session",
        "confidence": 1.0,
        "glossaryVersion": 0,
    }


def test_ambiguous_persistent_contexts_stay_session_scoped(tmp_path: Path) -> None:
    app = create_app(make_settings(tmp_path))
    novel = {
        "contentType": "auto",
        "sourceUrl": "https://novel.example/",
        "title": "Skyline — Chapter 1",
    }
    technical = {
        "contentType": "technical",
        "title": "README",
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        novel_response = client.post("/v1/contexts/resolve", json={"context": novel})
        technical_response = client.post(
            "/v1/contexts/resolve",
            json={"context": technical},
        )

    assert novel_response.status_code == 200
    assert novel_response.json() == {
        "scopeId": None,
        "contentType": "novel",
        "retention": "session",
        "confidence": 0.9,
        "glossaryVersion": 0,
    }
    assert technical_response.status_code == 200
    assert technical_response.json() == {
        "scopeId": None,
        "contentType": "technical",
        "retention": "session",
        "confidence": 1.0,
        "glossaryVersion": 0,
    }


def test_explicit_non_novel_context_uses_document_scope_even_for_same_title(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    first = {
        "contentType": "technical",
        "sourceUrl": "https://docs.example/guides/install?locale=en",
        "title": "README",
    }
    second = {
        "contentType": "technical",
        "sourceUrl": "https://docs.example/guides/upgrade?locale=en",
        "title": "README",
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        first_response = client.post("/v1/contexts/resolve", json={"context": first})
        second_response = client.post("/v1/contexts/resolve", json={"context": second})

    assert first_response.status_code == 200
    assert second_response.status_code == 200
    assert first_response.json()["contentType"] == "technical"
    assert first_response.json()["retention"] == "scope"
    assert first_response.json()["scopeId"] != second_response.json()["scopeId"]


def test_novel_scope_recognizes_numeric_chapter_paths_and_extended_title_markers(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))
    syosetu_ch5 = {
        "contentType": "auto",
        "sourceUrl": "https://ncode.syosetu.com/n1234ab/5/",
        "title": "異世界物語 5話",
    }
    syosetu_ch6 = {
        "contentType": "auto",
        "sourceUrl": "https://ncode.syosetu.com/n1234ab/6/",
        "title": "異世界物語 6話",
    }
    short_ch12 = {
        "contentType": "auto",
        "sourceUrl": "https://novel.example/works/starlight/12",
        "title": "Starlight - Ch. 12",
    }
    hash_ch13 = {
        "contentType": "auto",
        "sourceUrl": "https://novel.example/works/starlight/13",
        "title": "Starlight #13",
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        r5 = client.post("/v1/contexts/resolve", json={"context": syosetu_ch5})
        r6 = client.post("/v1/contexts/resolve", json={"context": syosetu_ch6})
        r12 = client.post("/v1/contexts/resolve", json={"context": short_ch12})
        r13 = client.post("/v1/contexts/resolve", json={"context": hash_ch13})

    assert r5.status_code == 200
    assert r6.status_code == 200
    assert r5.json()["contentType"] == "novel"
    assert r5.json()["retention"] == "scope"
    assert r5.json()["scopeId"] == r6.json()["scopeId"]
    assert r5.json()["scopeId"].startswith("novel:")

    assert r12.status_code == 200
    assert r13.status_code == 200
    assert r12.json()["contentType"] == "novel"
    assert r12.json()["retention"] == "scope"
    assert r12.json()["scopeId"] == r13.json()["scopeId"]
    assert r12.json()["scopeId"] != r5.json()["scopeId"]
