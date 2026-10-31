#include <jni.h>
#include <android/log.h>
#include "llama.h"
#include "chat.h"
#include "common.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <codecvt>
#include <cstdlib>
#include <locale>
#include <memory>
#include <mutex>
#include <stdexcept>

namespace {
thread_local std::string native_error;

struct Cancelled : std::runtime_error {
    Cancelled() : std::runtime_error("Generation cancelled") {}
};

struct Session {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    common_chat_templates_ptr templates;
    std::atomic<bool> cancelled{false};
    std::vector<llama_token> prev_prompt;
    std::vector<llama_token> checkpoint_tokens;
    std::vector<uint8_t> checkpoint_bytes;
    // Read by nativeLastStats from another thread while generation runs.
    std::array<std::atomic<double>, 4> stats{};
};

Session & session(jlong handle) {
    if (!handle) throw std::runtime_error("No model is loaded");
    return *reinterpret_cast<Session *>(handle);
}

std::string utf8(JNIEnv * env, jstring value) {
    if (!value) throw std::runtime_error("String argument must not be null");
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (!chars) throw std::runtime_error("Cannot read Java string");
    std::u16string text(reinterpret_cast<const char16_t *>(chars), env->GetStringLength(value));
    env->ReleaseStringChars(value, chars);
    return std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t>{}.to_bytes(text);
}

jstring java_string(JNIEnv * env, const std::string & value) {
    const auto text = std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t>{}.from_bytes(value);
    return env->NewString(reinterpret_cast<const jchar *>(text.data()), text.size());
}

void java_error(JNIEnv * env, const std::exception & error) {
    if (env->ExceptionCheck()) return;
    const char * type = dynamic_cast<const Cancelled *>(&error)
        ? "java/util/concurrent/CancellationException" : "java/lang/IllegalStateException";
    env->ThrowNew(env->FindClass(type), error.what());
}

void check_cancelled(const Session & state) {
    if (state.cancelled.load()) throw Cancelled();
}

common_chat_params format_prompt(Session & state, const std::string & system, const std::string & user) {
    common_chat_templates_inputs inputs;
    common_chat_msg system_message;
    system_message.role = "system";
    system_message.content = system;
    common_chat_msg user_message;
    user_message.role = "user";
    user_message.content = user;
    inputs.messages = {system_message, user_message};
    inputs.enable_thinking = false;
    inputs.add_generation_prompt = true;
    inputs.use_jinja = true;
    return common_chat_templates_apply(state.templates.get(), inputs);
}

void decode(Session & state, llama_token * tokens, int count) {
    check_cancelled(state);
    native_error.clear();
    const int result = llama_decode(state.context.get(), llama_batch_get_one(tokens, count));
    check_cancelled(state);
    if (result != 0) throw std::runtime_error("Prompt decode failed (" + std::to_string(result) + "): " + native_error);
}

// Greedy pick checked against the grammar; only a rejected argmax pays for masking the whole
// vocabulary, which with a 128k vocabulary otherwise dominates per-token time.
llama_token sample_greedy(llama_context * context, const llama_vocab * vocab, llama_sampler * grammar,
                          std::vector<llama_token_data> & candidates) {
    const float * logits = llama_get_logits_ith(context, -1);
    const int n_vocab = llama_vocab_n_tokens(vocab);
    const auto best = static_cast<llama_token>(std::max_element(logits, logits + n_vocab) - logits);
    llama_token_data single{best, logits[best], 0.0f};
    llama_token_data_array one{&single, 1, -1, false};
    llama_sampler_apply(grammar, &one);
    if (std::isfinite(single.logit)) return best;

    candidates.resize(n_vocab);
    for (int id = 0; id < n_vocab; ++id) candidates[id] = {id, logits[id], 0.0f};
    llama_token_data_array all{candidates.data(), candidates.size(), -1, false};
    llama_sampler_apply(grammar, &all);
    const auto allowed = std::max_element(all.data, all.data + all.size,
        [](const llama_token_data & a, const llama_token_data & b) { return a.logit < b.logit; });
    if (!std::isfinite(allowed->logit)) throw std::runtime_error("Grammar rejected every token");
    return allowed->id;
}

double seconds_since(std::chrono::steady_clock::time_point start) {
    return std::max(1e-9, std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count());
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeLoad(
    JNIEnv * env, jobject, jstring path, jint n_ctx, jint n_threads, jint n_gpu_layers) {
    try {
        if (n_ctx <= 0 || n_threads <= 0 || n_gpu_layers < 0) throw std::runtime_error("Invalid model parameters");
        static std::once_flag initialized;
        std::call_once(initialized, [] {
            llama_log_set([](ggml_log_level level, const char * text, void *) {
                if (level == GGML_LOG_LEVEL_ERROR) native_error = text;
                __android_log_write(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_DEBUG, "llama", text);
            }, nullptr);
            llama_backend_init();
        });
        auto state = std::make_unique<Session>();
        auto model_params = llama_model_default_params();
        model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
        model_params.n_gpu_layers = n_gpu_layers;
        native_error.clear();
        state->model.reset(llama_model_load_from_file(utf8(env, path).c_str(), model_params));
        if (!state->model) throw std::runtime_error("Model load failed: " + native_error);
        const char * chat_template = llama_model_chat_template(state->model.get(), nullptr);
        if (!chat_template || !*chat_template) throw std::runtime_error("Model has no embedded chat template");
        state->templates = common_chat_templates_init(state->model.get(), "");
        format_prompt(*state, "System prompt", "User message");
        auto context_params = llama_context_default_params();
        context_params.n_ctx = n_ctx;
        context_params.n_batch = std::min(n_ctx, 512);
        context_params.n_ubatch = context_params.n_batch;
        context_params.n_threads = n_threads;
        context_params.n_threads_batch = n_threads;
        context_params.abort_callback = [](void * data) { return static_cast<Session *>(data)->cancelled.load(); };
        context_params.abort_callback_data = state.get();
        native_error.clear();
        state->context.reset(llama_init_from_model(state->model.get(), context_params));
        if (!state->context) throw std::runtime_error("Context creation failed: " + native_error);
        return reinterpret_cast<jlong>(state.release());
    } catch (const std::exception & error) {
        java_error(env, error);
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeFree(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeGenerate(
    JNIEnv * env, jobject, jlong handle, jstring system, jstring user, jstring grammar, jint max_tokens) {
    try {
        auto & state = session(handle);
        try {
            check_cancelled(state);
            for (auto & value : state.stats) value.store(0.0);
            if (max_tokens <= 0) throw std::runtime_error("Maximum token count must be positive");
            const auto formatted = format_prompt(state, utf8(env, system), utf8(env, user));
            const auto vocab = llama_model_get_vocab(state.model.get());
            auto prompt = common_tokenize(vocab, formatted.prompt.str(), true, true);
            if (prompt.empty() || prompt.size() + static_cast<size_t>(max_tokens) > llama_n_ctx(state.context.get())) {
                throw std::runtime_error("Prompt and output budget exceed the model context size");
            }
            const auto grammar_text = utf8(env, grammar);
            if (grammar_text.empty()) throw std::runtime_error("Grammar must not be empty");
            std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
                llama_sampler_init_grammar(vocab, grammar_text.c_str(), "root"), llama_sampler_free);
            if (!sampler) throw std::runtime_error("Cannot initialize grammar sampler");
            std::vector<llama_token_data> candidates;

            const auto memory = llama_get_memory(state.context.get());
            size_t prefix = 0;
            while (prefix < prompt.size() && prefix < state.prev_prompt.size() &&
                   prompt[prefix] == state.prev_prompt[prefix]) ++prefix;
            // Decode the final prompt token to restore next-token logits.
            prefix = std::min(prefix, prompt.size() - 1);
            llama_memory_clear(memory, true);
            size_t offset = 0;
            if (!state.checkpoint_bytes.empty() && state.checkpoint_tokens.size() <= prefix &&
                std::equal(state.checkpoint_tokens.begin(), state.checkpoint_tokens.end(), prompt.begin())) {
                if (!llama_state_seq_set_data(state.context.get(), state.checkpoint_bytes.data(),
                                              state.checkpoint_bytes.size(), 0)) {
                    throw std::runtime_error("Cannot restore prompt checkpoint");
                }
                offset = state.checkpoint_tokens.size();
            }
            const size_t reused = offset;
            // Replace an unusable (too long) checkpoint too, or reuse would stop after the user message changes.
            const bool capture = prefix > reused;
            const auto prompt_start = std::chrono::steady_clock::now();
            while (offset < prompt.size()) {
                const size_t end = capture && offset < prefix ? prefix : prompt.size();
                const int count = std::min<size_t>(llama_n_batch(state.context.get()), end - offset);
                decode(state, prompt.data() + offset, count);
                offset += count;
                if (capture && offset == prefix) {
                    std::vector<uint8_t> bytes(llama_state_seq_get_size(state.context.get(), 0));
                    if (bytes.empty() || llama_state_seq_get_data(state.context.get(), bytes.data(), bytes.size(), 0) != bytes.size()) {
                        throw std::runtime_error("Cannot capture prompt checkpoint");
                    }
                    state.checkpoint_tokens.assign(prompt.begin(), prompt.begin() + prefix);
                    state.checkpoint_bytes = std::move(bytes);
                }
            }
            state.prev_prompt = prompt;
            state.stats[0].store(static_cast<double>(prompt.size() - reused));
            state.stats[1].store(state.stats[0].load() / seconds_since(prompt_start));
            __android_log_print(ANDROID_LOG_INFO, "llama_jni", "prompt: %zu tokens (%zu reused), %.1f tok/s",
                                prompt.size() - reused, reused, state.stats[1].load());
            const auto generation_start = std::chrono::steady_clock::now();
            std::string output;
            double sample_seconds = 0;
            for (int i = 0; i < max_tokens; ++i) {
                check_cancelled(state);
                const auto sample_start = std::chrono::steady_clock::now();
                auto token = sample_greedy(state.context.get(), vocab, sampler.get(), candidates);
                sample_seconds += seconds_since(sample_start);
                check_cancelled(state);
                if (llama_vocab_is_eog(vocab, token)) break;
                llama_sampler_accept(sampler.get(), token);
                output += common_token_to_piece(vocab, token, false);
                decode(state, &token, 1);
                const int generated = static_cast<int>(state.stats[2].load()) + 1;
                state.stats[2].store(generated);
                state.stats[3].store(generated / seconds_since(generation_start));
                if (generated % 16 == 0) {
                    __android_log_print(ANDROID_LOG_INFO, "llama_jni", "generated %d tokens, %.1f tok/s, sampling %.0f%%",
                                        generated, state.stats[3].load(),
                                        100.0 * sample_seconds / seconds_since(generation_start));
                }
            }
            check_cancelled(state);
            state.stats[3].store(state.stats[2].load() / seconds_since(generation_start));
            __android_log_print(ANDROID_LOG_INFO, "llama_jni", "done: %d tokens, %.1f tok/s",
                                static_cast<int>(state.stats[2].load()), state.stats[3].load());
            return java_string(env, output);
        } catch (...) {
            llama_memory_clear(llama_get_memory(state.context.get()), true);
            state.prev_prompt.clear();
            throw;
        }
    } catch (const std::exception & error) {
        java_error(env, error);
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeCancel(JNIEnv * env, jobject, jlong handle) {
    try { session(handle).cancelled.store(true); } catch (const std::exception & error) { java_error(env, error); }
}

extern "C" JNIEXPORT void JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeResetCancel(JNIEnv * env, jobject, jlong handle) {
    try { session(handle).cancelled.store(false); } catch (const std::exception & error) { java_error(env, error); }
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeLastStats(JNIEnv * env, jobject, jlong handle) {
    try {
        auto & state = session(handle);
        auto result = env->NewDoubleArray(4);
        double values[4];
        for (int i = 0; i < 4; ++i) values[i] = state.stats[i].load();
        if (result) env->SetDoubleArrayRegion(result, 0, 4, values);
        return result;
    } catch (const std::exception & error) { java_error(env, error); return nullptr; }
}

extern "C" JNIEXPORT jint JNICALL
Java_tw_luitl_noveltranslator_local_LlamaNative_nativeCountTokens(JNIEnv * env, jobject, jlong handle, jstring text) {
    try {
        return common_tokenize(session(handle).context.get(), utf8(env, text), false, false).size();
    } catch (const std::exception & error) { java_error(env, error); return 0; }
}
