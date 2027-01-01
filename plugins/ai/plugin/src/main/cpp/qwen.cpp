// The little of llama.cpp that Engine needs: tokens in, the likeliest next token out, with what
// was read before kept, so that typing only costs what changed.
#include <jni.h>

#include <atomic>
#include <cmath>
#include <string>
#include <vector>

#include "llama.h"

namespace {

struct Runner {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::vector<llama_token> past;          // what the memory holds
    std::atomic<bool> cancelled{false};
};

bool aborted(void * data) {
    return static_cast<Runner *>(data)->cancelled.load();
}

void quiet(ggml_log_level, const char *, void *) {}

Runner * of(jlong handle) {
    return reinterpret_cast<Runner *>(handle);
}

void forget(Runner * r) {
    llama_memory_clear(llama_get_memory(r->ctx), true);
    r->past.clear();
}

bool decode(Runner * r, llama_token * tokens, int count) {
    if (llama_decode(r->ctx, llama_batch_get_one(tokens, count)) != 0) {
        forget(r);          // an aborted batch may have left half of itself behind
        return false;
    }
    r->past.insert(r->past.end(), tokens, tokens + count);
    return true;
}

}  // namespace

#define API(type, name) extern "C" JNIEXPORT type JNICALL Java_pro_pixelx_ai_Native_##name

API(jlong, open)(JNIEnv * env, jclass, jstring path, jint size, jint threads) {
    llama_log_set(quiet, nullptr);
    llama_backend_init();
    const char * file = env->GetStringUTFChars(path, nullptr);
    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(file, model_params);
    env->ReleaseStringUTFChars(path, file);
    if (!model) return 0;
    llama_context_params params = llama_context_default_params();
    params.n_ctx = size;
    params.n_batch = 64;
    params.n_ubatch = 64;
    params.n_threads = threads;
    params.n_threads_batch = threads;
    llama_context * ctx = llama_init_from_model(model, params);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }
    Runner * r = new Runner();
    r->model = model;
    r->ctx = ctx;
    r->vocab = llama_model_get_vocab(model);
    llama_set_abort_callback(ctx, aborted, r);
    return reinterpret_cast<jlong>(r);
}

API(void, free)(JNIEnv *, jclass, jlong handle) {
    Runner * r = of(handle);
    llama_free(r->ctx);
    llama_model_free(r->model);
    delete r;
}

API(void, cancel)(JNIEnv *, jclass, jlong handle, jboolean on) {
    of(handle)->cancelled.store(on);
}

API(jintArray, tokenize)(JNIEnv * env, jclass, jlong handle, jbyteArray text, jboolean special) {
    Runner * r = of(handle);
    int length = env->GetArrayLength(text);
    std::string bytes(length, '\0');
    env->GetByteArrayRegion(text, 0, length, reinterpret_cast<jbyte *>(&bytes[0]));
    std::vector<llama_token> tokens(length + 8);
    int n = llama_tokenize(r->vocab, bytes.data(), length, tokens.data(), (int) tokens.size(), false, special);
    if (n < 0) n = 0;
    jintArray out = env->NewIntArray(n);
    env->SetIntArrayRegion(out, 0, n, reinterpret_cast<const jint *>(tokens.data()));
    return out;
}

// Reads the prompt, skipping what is already in memory from the last time.
API(jboolean, feed)(JNIEnv * env, jclass, jlong handle, jintArray prompt) {
    Runner * r = of(handle);
    int n = env->GetArrayLength(prompt);
    if (n == 0) return false;
    std::vector<llama_token> tokens(n);
    env->GetIntArrayRegion(prompt, 0, n, reinterpret_cast<jint *>(tokens.data()));
    size_t same = 0;
    while (same < r->past.size() && same < (size_t) n - 1 && r->past[same] == tokens[same]) same++;
    // the last token is always read again: its guess for the next one is what we are after
    if (llama_memory_seq_rm(llama_get_memory(r->ctx), 0, (llama_pos) same, -1)) {
        r->past.resize(same);
    } else {
        forget(r);
        same = 0;
    }
    for (int at = (int) same; at < n; at += 64) {
        if (r->cancelled.load() || !decode(r, tokens.data() + at, n - at < 64 ? n - at : 64)) return false;
    }
    return true;
}

// The likeliest next token (rank 0) or the second (rank 1). info: its probability, and by how much
// the likeliest led the second.
API(jint, pick)(JNIEnv * env, jclass, jlong handle, jint rank, jfloatArray info) {
    Runner * r = of(handle);
    const float * logits = llama_get_logits_ith(r->ctx, -1);
    int size = llama_vocab_n_tokens(r->vocab);
    int best = 0, next = 1;
    if (logits[next] > logits[best]) { best = 1; next = 0; }
    for (int i = 2; i < size; i++) {
        if (logits[i] > logits[best]) { next = best; best = i; }
        else if (logits[i] > logits[next]) { next = i; }
    }
    int chosen = rank == 0 ? best : next;
    double sum = 0;
    for (int i = 0; i < size; i++) sum += std::exp((double) logits[i] - logits[best]);
    float out[2] = {(float) (std::exp((double) logits[chosen] - logits[best]) / sum), logits[best] - logits[next]};
    env->SetFloatArrayRegion(info, 0, 2, out);
    return chosen;
}

API(jboolean, accept)(JNIEnv *, jclass, jlong handle, jint token) {
    llama_token one = token;
    return decode(of(handle), &one, 1);
}

API(jboolean, end)(JNIEnv *, jclass, jlong handle, jint token) {
    return llama_vocab_is_eog(of(handle)->vocab, token);
}

API(jbyteArray, piece)(JNIEnv * env, jclass, jlong handle, jint token) {
    char buffer[256];
    int n = llama_token_to_piece(of(handle)->vocab, token, buffer, sizeof(buffer), 0, false);
    if (n < 0) n = 0;
    jbyteArray out = env->NewByteArray(n);
    env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte *>(buffer));
    return out;
}
