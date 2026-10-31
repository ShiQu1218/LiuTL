# On-device LLM translation provider — design

Date: 2026-10-31 · Branch: `feat/on-device-llm` · Target device: Samsung Galaxy S24 Ultra (Snapdragon 8 Gen 3, Adreno 750, 12 GB RAM)

## Goal

The app must translate pages fully offline on the phone with a local GGUF model, without the
translation server, Tailscale, or any cloud API. Models are installed from Hugging Face, and can be
deleted or switched. Network access is only needed while downloading a model.

Default model: `AtomicChat/LFM3-1.7B-Uncensored-GGUF`, file `LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf`
(1,132,208,000 bytes). `LFM3-1.7B-Uncensored-AD-Q6_K.gguf` (1,587,969,920 bytes) stays selectable.
GGUF architecture is `lfm3`; its chat template enables thinking by default.

## Decisions

- Add a new provider `TranslationProvider.ON_DEVICE` ("手機本地模型") and make it the default for
  fresh installs. All existing providers (local server, Gemini, OpenAI, Grok, OpenRouter, ChatGPT
  Web) stay unchanged and selectable.
- Inference engine: llama.cpp vendored as a git submodule (`android-app/app/src/main/cpp/llama.cpp`),
  built with NDK/CMake for `arm64-v8a` only, plus a small JNI layer.
- Model source: user enters any Hugging Face repo id; the app lists its `.gguf` files with sizes;
  the LFM3 repo is prefilled.
- Out of scope (YAGNI): glossary term-candidate extraction, multiple models loaded at once,
  private/gated Hugging Face repos, the server-side JSON frame normalization (replaced by grammar).

## Architecture

| Unit | Responsibility |
|---|---|
| `app/src/main/cpp/` (CMake + `llama_jni.cpp`) | Load GGUF via mmap, apply the GGUF chat template with `enable_thinking=false`, grammar-constrained greedy generation, system-prompt KV prefix reuse, per-token cancellation, timing stats, optional GPU offload |
| `local/LlamaSession.kt` | Kotlin JNI wrapper. At most one model loaded. A `Mutex` serializes inference. `load`, `unload`, `generate`, `cancel`, `lastStats` |
| `local/LocalTranslator.kt` | Interface + implementation: `TranslationRequest` → `TranslationResponse` (the same types the server path uses). Builds the prompt, validates the output |
| `local/LocalPrompts.kt` | Kotlin port of `server/app/prompts.py` `build_translation_system_prompt` (without glossary/term candidates) |
| `local/ModelRepository.kt` | Hugging Face listing, download, sha256 verification, delete, active-model selection |
| Settings UI section "本地模型" | Repo input, file list with sizes, download progress, delete, activate, GPU toggle, last-run tok/s |

### Integration seam

`TranslationEngine` calls `apiClient.translate(...)` at one place (`TranslationEngine.kt` ~line 471).
When `options.provider == ON_DEVICE` it calls `LocalTranslator.translate(request)` instead, and it
skips `fetchHealth`, `fetchModelCatalog`, and the remote cache-namespace lookup. The cache namespace
is derived locally as `on-device:<model sha256 first 16 hex>:<LOCAL_PROMPT_VERSION>`, so the Room
cache keeps working and a model switch never reuses translations from another model.

`ON_DEVICE.usesCloudProvider` is false; `usesGatewayProvider` is false (no server). The engine uses
the small cloud windows for this provider: prefetch 2, ahead window 8, batch ≤ 4 paragraphs and
≤ 3,000 characters.

## Inference details

- Prompt: system prompt from `LocalPrompts` (Taiwan Traditional Chinese rules, link boundary token
  rules `[[NT_LINK_<n>_START]]`/`[[NT_LINK_<n>_END]]`, content-type profile). User message is the
  JSON `{"sourceLanguage","targetLanguage","segments":[{"id","text"}]}` in the same shape the server
  sends to LM Studio (check `server/app/lm_studio.py` and copy it).
- Chat template: use llama.cpp `common` chat-template support (jinja) on the template embedded in
  the GGUF, passing `enable_thinking=false`. If the template cannot be applied, fail the load with a
  clear message.
- Output constraint: GBNF grammar forcing `{"translations":[{"id":"…","text":"…"}, …]}`.
- Sampling: greedy (temperature 0). `max_tokens = inputTokens * 2 + 256`.
- KV prefix reuse: tokenize the templated prompt; keep the tokens of the previous call; reuse the
  common prefix in the KV cache (remove the rest with `llama_memory_seq_rm` or the equivalent API
  in the pinned llama.cpp version) and only decode the new suffix.
- Context: `n_ctx = 4096`, mmap on, 6 threads.
- GPU: build llama.cpp with `GGML_OPENCL=ON` as well; settings toggle "GPU 加速（實驗）", default off,
  maps to `n_gpu_layers = 99` vs `0`. Manifest declares
  `<uses-native-library android:name="libOpenCL.so" android:required="false"/>`. If GPU load fails,
  reload on CPU and report once.
- Lifecycle: load lazily on first translation; unload on `onTrimMemory(level >= TRIM_MEMORY_BACKGROUND)`
  and before switching or deleting the active model.
- Stats: after each generation record prompt tokens/s and generation tokens/s; the settings section
  shows the last values.

## Output validation

Port from the server path what still applies with grammar-constrained output:
- every request id appears exactly once, no extra ids;
- link boundary tokens are preserved per segment (port `server/app/link_boundaries.py`
  `link_boundaries_preserved`).
On failure, retry the batch once; if it fails again, throw `TranslationApiException` so the
existing error UI shows it.

## Model management

1. `GET https://huggingface.co/api/models/{repo}/tree/main` → keep entries with `type == "file"`
   and path ending in `.gguf` (top level only); show path and `size`; keep `lfs.oid` as sha256.
2. Download `https://huggingface.co/{repo}/resolve/main/{file}` through Android `DownloadManager`
   (same approach as `browser/BrowserDownloadManager.kt`) into
   `getExternalFilesDir("models")/<owner>__<name>/<file>`. Progress comes from `DownloadManager` queries.
3. After completion verify sha256 against `lfs.oid`; on mismatch delete the file and report.
4. Installed models = files present under the models directory with stored metadata (repo, file,
   sha256, size) in `SettingsRepository` (DataStore). Active model path also lives there.
5. Delete: if active, unload and clear the active model first.
6. Validation: repo id must match `^[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}$`;
   file names must end in `.gguf` and contain no `/`, `\`, or `..`; require free space ≥ size + 500 MB
   (`StatFs`) before enqueueing. HTTP 401/403/404 from Hugging Face → "repo 不存在或需要授權".

## Error handling

- No active model when translating with `ON_DEVICE` → message "請先下載本地模型" and open settings.
- Load failure (unsupported architecture, out of memory, corrupt file) → message with the native
  error text; session stays unloaded; the app must not crash (native errors are returned, not aborted).
- Cancellation from the dynamic island stops generation within one token.

## Testing

- JVM unit tests: prompt parity with `server/app/prompts.py` for the same inputs (golden strings);
  output validation (ids, link tokens); Hugging Face tree JSON parsing; repo/file validation;
  namespace derivation; `TranslationEngine` routing for `ON_DEVICE` with a fake `LocalTranslator`;
  provider default for fresh settings.
- Instrumented test (device only, arm64): load a tiny GGUF, generate under grammar, cancel.
- Manual on S24 Ultra: Q4_K_M and Q6_K × CPU and GPU, record prompt/generation tok/s.

## Implementation phases

Each phase ends with `./gradlew :app:testDebugUnitTest :app:assembleDebug` passing and a commit.

1. **Native build**: add llama.cpp submodule (pin a recent commit that supports `lfm3`), CMake,
   `abiFilters arm64-v8a`, JNI skeleton with `load/unload/generate/cancel`, `LlamaSession.kt`.
   Builds an APK containing `libllama_jni.so`.
2. **Local translator**: `LocalPrompts`, grammar, KV prefix reuse, `LocalTranslator`, output
   validation, `ON_DEVICE` provider, engine routing + namespace, default provider. Unit tests.
3. **Model management**: `ModelRepository` (HF listing, DownloadManager download, sha256, delete,
   activate), settings storage, unit tests.
4. **UI + lifecycle**: settings section "本地模型", GPU toggle, stats, "請先下載本地模型" flow,
   `onTrimMemory` unload, manifest OpenCL entry.
5. **Docs**: update `README.md` and `docs/architecture.md` for the offline mode.
