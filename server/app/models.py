from __future__ import annotations

from enum import Enum

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

LANGUAGE_PATTERN = r"^[A-Za-z0-9][A-Za-z0-9._-]*$"
MODEL_ID_MAX_LENGTH = 256
API_KEY_MAX_LENGTH = 4096
SCOPE_ID_PATTERN = r"^[A-Za-z0-9][A-Za-z0-9._:-]{0,255}$"
TERM_MAX_LENGTH = 256
PRECEDING_CONTEXT_MAX_ITEMS = 6
PRECEDING_CONTEXT_TEXT_MAX_LENGTH = 2000


class TranslationProvider(str, Enum):
    """Translation provider selected by the Android client."""

    LOCAL_SERVER = "local_server"
    GEMINI = "gemini"
    OPENAI = "openai"
    GROK = "grok"
    OPENROUTER = "openrouter"
    CHATGPT_WEB = "chatgpt_web"

    @property
    def is_cloud(self) -> bool:
        return self in {
            TranslationProvider.GEMINI,
            TranslationProvider.OPENAI,
            TranslationProvider.GROK,
            TranslationProvider.OPENROUTER,
        }

    @property
    def uses_gateway(self) -> bool:
        return self is not TranslationProvider.LOCAL_SERVER


class TranslationContentType(str, Enum):
    """Translation profile used for context resolution and prompt behaviour."""

    AUTO = "auto"
    NOVEL = "novel"
    TECHNICAL = "technical"
    LOCALIZATION = "localization"
    FORMAL_DOCUMENT = "formal_document"
    GENERIC = "generic"


class RetentionPolicy(str, Enum):
    """How long derived terminology may be retained."""

    AUTO = "auto"
    SESSION = "session"
    SCOPE = "scope"


class TranslationCacheMode(str, Enum):
    """Whether a translation request may use persistent server cache storage."""

    PERSISTENT = "persistent"
    EPHEMERAL = "ephemeral"


class GlossaryTermStatus(str, Enum):
    CANDIDATE = "candidate"
    CONFIRMED = "confirmed"
    LOCKED = "locked"
    REJECTED = "rejected"


class TranslationContext(BaseModel):
    """Optional metadata used to isolate terminology from unrelated translations."""

    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    content_type: TranslationContentType = Field(
        default=TranslationContentType.AUTO,
        alias="contentType",
    )
    scope_id: str | None = Field(
        default=None,
        alias="scopeId",
        min_length=1,
        max_length=256,
        pattern=SCOPE_ID_PATTERN,
    )
    source_url: str | None = Field(
        default=None,
        alias="sourceUrl",
        min_length=1,
        max_length=2048,
    )
    title: str | None = Field(default=None, min_length=1, max_length=512)
    author: str | None = Field(default=None, min_length=1, max_length=256)
    retention: RetentionPolicy = RetentionPolicy.AUTO

    @field_validator("scope_id", "source_url", "title", "author", mode="before")
    @classmethod
    def strip_optional_text(cls, value: object) -> object:
        if isinstance(value, str):
            value = value.strip()
            if not value:
                raise ValueError("value must not be blank")
        return value


class PrecedingContextItem(BaseModel):
    """One preceding paragraph pair used to preserve continuity across batches."""

    model_config = ConfigDict(extra="forbid")

    source: str = Field(
        min_length=1,
        max_length=PRECEDING_CONTEXT_TEXT_MAX_LENGTH,
    )
    translation: str | None = Field(
        default=None,
        max_length=PRECEDING_CONTEXT_TEXT_MAX_LENGTH,
    )

    @field_validator("source")
    @classmethod
    def strip_source(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("source must not be blank")
        return value

    @field_validator("translation", mode="before")
    @classmethod
    def strip_optional_translation(cls, value: object) -> object:
        if isinstance(value, str):
            value = value.strip()
            if not value:
                return None
        return value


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
    provider: TranslationProvider = TranslationProvider.LOCAL_SERVER
    model: str | None = Field(
        default=None,
        min_length=1,
        max_length=MODEL_ID_MAX_LENGTH,
    )
    context: TranslationContext | None = None
    cache_mode: TranslationCacheMode = Field(
        default=TranslationCacheMode.PERSISTENT,
        alias="cacheMode",
    )
    preceding_context: list[PrecedingContextItem] = Field(
        default_factory=list,
        alias="precedingContext",
        max_length=PRECEDING_CONTEXT_MAX_ITEMS,
    )
    items: list[TranslateItem] = Field(min_length=1)

    @field_validator("chapter_key")
    @classmethod
    def reject_blank_chapter_key(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("chapterKey must not be blank")
        return value

    @field_validator("model", mode="before")
    @classmethod
    def reject_blank_model(cls, value: object) -> object:
        if isinstance(value, str):
            value = value.strip()
            if not value:
                raise ValueError("model must not be blank")
        return value

    @model_validator(mode="after")
    def reject_duplicate_item_ids(self) -> TranslateRequest:
        ids = [item.id for item in self.items]
        if len(ids) != len(set(ids)):
            raise ValueError("item ids must be unique within a request")
        return self


class TranslationItemError(BaseModel):
    code: str
    message: str


class TranslationItem(BaseModel):
    id: str
    # None only when this item failed; the other items of the batch still succeed.
    text: str | None
    cached: bool
    error: TranslationItemError | None = None


class TranslateResponse(BaseModel):
    translations: list[TranslationItem]
    model: str
    cache_namespace: str = Field(alias="cacheNamespace")

    model_config = ConfigDict(populate_by_name=True)


class TranslationModel(BaseModel):
    id: str = Field(min_length=1, max_length=MODEL_ID_MAX_LENGTH)
    cache_namespace: str = Field(alias="cacheNamespace")

    model_config = ConfigDict(populate_by_name=True)


class ModelsResponse(BaseModel):
    default_model: str = Field(alias="defaultModel")
    models: list[TranslationModel]

    model_config = ConfigDict(populate_by_name=True)


class ProviderCredentialRequest(BaseModel):
    """An API key received once, encrypted, and never returned by the API."""

    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    api_key: str = Field(
        alias="apiKey",
        min_length=1,
        max_length=API_KEY_MAX_LENGTH,
    )

    @field_validator("api_key")
    @classmethod
    def reject_blank_api_key(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("apiKey must not be blank")
        return value


class ProviderCredentialStatus(BaseModel):
    provider: TranslationProvider
    configured: bool


class ProviderCredentialCatalog(BaseModel):
    providers: list[ProviderCredentialStatus]


class HealthResponse(BaseModel):
    status: str
    version: str
    model: str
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


class ContextResolveRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    context: TranslationContext


class ContextResolutionResponse(BaseModel):
    scope_id: str | None = Field(alias="scopeId")
    content_type: TranslationContentType = Field(alias="contentType")
    retention: RetentionPolicy
    confidence: float = Field(ge=0, le=1)
    glossary_version: int = Field(alias="glossaryVersion", ge=0)

    model_config = ConfigDict(populate_by_name=True)


class GlossaryTermRequest(BaseModel):
    """Manual review result or explicit terminology entry for one scope."""

    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    source_term: str = Field(alias="sourceTerm", min_length=1, max_length=TERM_MAX_LENGTH)
    target_term: str = Field(alias="targetTerm", min_length=1, max_length=TERM_MAX_LENGTH)
    target_language: str = Field(
        default="zh-Hant-TW",
        alias="targetLanguage",
        min_length=1,
        max_length=64,
        pattern=LANGUAGE_PATTERN,
    )
    term_type: str = Field(default="term", alias="termType", min_length=1, max_length=64)
    status: GlossaryTermStatus = GlossaryTermStatus.CONFIRMED
    confidence: float = Field(default=1.0, ge=0, le=1)

    @field_validator("source_term", "target_term", "term_type")
    @classmethod
    def strip_term_text(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("value must not be blank")
        return value


class GlossaryTermResponse(BaseModel):
    id: int
    source_term: str = Field(alias="sourceTerm")
    target_term: str = Field(alias="targetTerm")
    target_language: str = Field(alias="targetLanguage")
    term_type: str = Field(alias="termType")
    status: GlossaryTermStatus
    confidence: float = Field(ge=0, le=1)
    occurrence_count: int = Field(alias="occurrenceCount", ge=0)

    model_config = ConfigDict(populate_by_name=True)


class GlossaryTermsResponse(BaseModel):
    scope_id: str = Field(alias="scopeId")
    glossary_version: int = Field(alias="glossaryVersion", ge=0)
    terms: list[GlossaryTermResponse]

    model_config = ConfigDict(populate_by_name=True)
