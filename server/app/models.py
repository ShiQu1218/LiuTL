from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


LANGUAGE_PATTERN = r"^[A-Za-z0-9][A-Za-z0-9._-]*$"


class TranslateItem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(min_length=1, max_length=256)
    text: str

    @field_validator("id")
    @classmethod
    def reject_blank_id(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("id must not be blank")
        return value


class TranslateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    chapter_key: str = Field(alias="chapterKey", min_length=1, max_length=1024)
    source_language: str = Field(
        default="auto",
        alias="sourceLanguage",
        min_length=1,
        max_length=64,
        pattern=LANGUAGE_PATTERN,
    )
    target_language: str = Field(
        default="zh-Hant-TW",
        alias="targetLanguage",
        min_length=1,
        max_length=64,
        pattern=LANGUAGE_PATTERN,
    )
    items: list[TranslateItem] = Field(min_length=1)

    @field_validator("chapter_key")
    @classmethod
    def reject_blank_chapter_key(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("chapterKey must not be blank")
        return value

    @model_validator(mode="after")
    def reject_duplicate_item_ids(self) -> "TranslateRequest":
        ids = [item.id for item in self.items]
        if len(ids) != len(set(ids)):
            raise ValueError("item ids must be unique within a request")
        return self


class TranslationItem(BaseModel):
    id: str
    text: str
    cached: bool


class TranslateResponse(BaseModel):
    translations: list[TranslationItem]
    model: str
    cache_namespace: str = Field(alias="cacheNamespace")

    model_config = ConfigDict(populate_by_name=True)


class HealthResponse(BaseModel):
    status: str
    version: str
    cache_namespace: str = Field(alias="cacheNamespace")

    model_config = ConfigDict(populate_by_name=True)


class ReadyResponse(BaseModel):
    status: str
    cache: str
    lm_studio: str = Field(alias="lmStudio")
    model: str
    model_advertised: bool = Field(alias="modelAdvertised")
    cache_namespace: str = Field(alias="cacheNamespace")

    model_config = ConfigDict(populate_by_name=True)
