/*
 * The transformer of Model.java in C: int8 weights are used as they are, and the activations are
 * quantized to int8 on the fly, so that a matrix is multiplied with 8-bit dot products (16 per
 * instruction on phones with the ARMv8.2 dot-product extension).
 */
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#ifdef __aarch64__
#include <arm_neon.h>
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1 << 20)
#endif
#endif

typedef struct { int rows, cols; int8_t *q; float *scale; } Matrix;
typedef struct { float *norm1, *norm2; Matrix qkv, out, gate, up, down; } Layer;

typedef struct {
    int vocab, dim, layers, heads, ff, ctx, head, dotprod;
    Matrix emb;
    Layer *layer;
    float *norm, *cos, *sin, *keys, *values;
    /* work space */
    float *x, *n, *all, *mixed, *score, *g, *u, *tmp;
    int8_t *qx;
} Model;

static int32_t dot_plain(const int8_t *a, const int8_t *b, int n) {
    int32_t s = 0;
    for (int i = 0; i < n; i++) s += a[i] * b[i];
    return s;
}

#ifdef __aarch64__
#ifdef __clang__                            /* the NDK */
__attribute__((target("dotprod")))
#else                                       /* gcc, in the CI check on ARM */
__attribute__((target("+dotprod")))
#endif
static void rows_dotprod(const Matrix *m, const int8_t *x, float factor, float *y) {
    for (int r = 0; r < m->rows; r++) {
        const int8_t *row = m->q + (size_t) r * m->cols;
        int32x4_t s0 = vdupq_n_s32(0), s1 = vdupq_n_s32(0);
        int i = 0;
        for (; i + 32 <= m->cols; i += 32) {
            s0 = vdotq_s32(s0, vld1q_s8(row + i), vld1q_s8(x + i));
            s1 = vdotq_s32(s1, vld1q_s8(row + i + 16), vld1q_s8(x + i + 16));
        }
        int32_t s = vaddvq_s32(vaddq_s32(s0, s1)) + dot_plain(row + i, x + i, m->cols - i);
        y[r] = (float) s * m->scale[r] * factor;
    }
}
#endif

static void rows_any(const Matrix *m, const int8_t *x, float factor, float *y) {
    for (int r = 0; r < m->rows; r++) {
        const int8_t *row = m->q + (size_t) r * m->cols;
        int32_t s = 0;
        int i = 0;
#ifdef __aarch64__
        int32x4_t sum = vdupq_n_s32(0);
        for (; i + 16 <= m->cols; i += 16) {
            int8x16_t a = vld1q_s8(row + i), b = vld1q_s8(x + i);
            sum = vpadalq_s16(sum, vmull_s8(vget_low_s8(a), vget_low_s8(b)));
            sum = vpadalq_s16(sum, vmull_high_s8(a, b));
        }
        s = vaddvq_s32(sum);
#endif
        s += dot_plain(row + i, x + i, m->cols - i);
        y[r] = (float) s * m->scale[r] * factor;
    }
}

/* y = m * x */
static void times(Model *model, const Matrix *m, const float *x, float *y) {
    float top = 1e-8f;
    for (int i = 0; i < m->cols; i++) top = fmaxf(top, fabsf(x[i]));
    float inverse = 127.0f / top;
    for (int i = 0; i < m->cols; i++) model->qx[i] = (int8_t) lrintf(x[i] * inverse);
#ifdef __aarch64__
    if (model->dotprod) {
        rows_dotprod(m, model->qx, top / 127.0f, y);
        return;
    }
#endif
    rows_any(m, model->qx, top / 127.0f, y);
}

static void normalize(const float *x, const float *weight, float *y, int n) {
    float sum = 0;
    for (int i = 0; i < n; i++) sum += x[i] * x[i];
    float scale = 1.0f / sqrtf(sum / n + 1e-6f);
    for (int i = 0; i < n; i++) y[i] = x[i] * scale * weight[i];
}

static void rotate(Model *m, float *v, int pos) {
    const float *c = m->cos + pos * (m->head / 2), *s = m->sin + pos * (m->head / 2);
    for (int i = 0; i < m->head / 2; i++) {
        float a = v[2 * i], b = v[2 * i + 1];
        v[2 * i] = a * c[i] - b * s[i];
        v[2 * i + 1] = a * s[i] + b * c[i];
    }
}

static void step(Model *m, int token, int pos) {
    int dim = m->dim, head = m->head;
    float *x = m->x;
    for (int i = 0; i < dim; i++) x[i] = m->emb.q[(size_t) token * dim + i] * m->emb.scale[token];
    for (int l = 0; l < m->layers; l++) {
        Layer *layer = &m->layer[l];
        normalize(x, layer->norm1, m->n, dim);
        times(m, &layer->qkv, m->n, m->all);
        for (int h = 0; h < m->heads; h++) {
            rotate(m, m->all + h * head, pos);
            rotate(m, m->all + dim + h * head, pos);
        }
        float *keys = m->keys + (size_t) l * m->ctx * dim, *values = m->values + (size_t) l * m->ctx * dim;
        memcpy(keys + (size_t) pos * dim, m->all + dim, dim * sizeof(float));
        memcpy(values + (size_t) pos * dim, m->all + 2 * dim, dim * sizeof(float));
        memset(m->mixed, 0, dim * sizeof(float));
        float scale = 1.0f / sqrtf((float) head);
        for (int h = 0; h < m->heads; h++) {
            const float *query = m->all + h * head;
            float top = -INFINITY;
            for (int p = 0; p <= pos; p++) {
                const float *key = keys + (size_t) p * dim + h * head;
                float s = 0;
                for (int i = 0; i < head; i++) s += query[i] * key[i];
                m->score[p] = s * scale;
                top = fmaxf(top, m->score[p]);
            }
            float sum = 0;
            for (int p = 0; p <= pos; p++) sum += m->score[p] = expf(m->score[p] - top);
            for (int p = 0; p <= pos; p++) {
                float w = m->score[p] / sum;
                const float *v = values + (size_t) p * dim + h * head;
                float *into = m->mixed + h * head;
                for (int i = 0; i < head; i++) into[i] += w * v[i];
            }
        }
        times(m, &layer->out, m->mixed, m->tmp);
        for (int i = 0; i < dim; i++) x[i] += m->tmp[i];
        normalize(x, layer->norm2, m->n, dim);
        times(m, &layer->gate, m->n, m->g);
        times(m, &layer->up, m->n, m->u);
        for (int i = 0; i < m->ff; i++) m->g[i] = m->g[i] / (1.0f + expf(-m->g[i])) * m->u[i];
        times(m, &layer->down, m->g, m->tmp);
        for (int i = 0; i < dim; i++) x[i] += m->tmp[i];
    }
}

#define API(type, name) JNIEXPORT type JNICALL Java_pro_pixelx_ai_Native_##name

API(jlong, create)(JNIEnv *env, jclass c, jint vocab, jint dim, jint layers, jint heads, jint ff, jint ctx) {
    Model *m = calloc(1, sizeof(Model));
    if (!m) return 0;
    m->vocab = vocab, m->dim = dim, m->layers = layers, m->heads = heads, m->ff = ff, m->ctx = ctx;
    m->head = dim / heads;
#ifdef __aarch64__
    m->dotprod = (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
#endif
    m->layer = calloc(layers, sizeof(Layer));
    m->cos = malloc(sizeof(float) * ctx * (m->head / 2));
    m->sin = malloc(sizeof(float) * ctx * (m->head / 2));
    m->keys = malloc(sizeof(float) * (size_t) layers * ctx * dim);
    m->values = malloc(sizeof(float) * (size_t) layers * ctx * dim);
    int wide = ff > 3 * dim ? ff : 3 * dim;
    m->x = malloc(sizeof(float) * dim);
    m->n = malloc(sizeof(float) * dim);
    m->tmp = malloc(sizeof(float) * dim);
    m->mixed = malloc(sizeof(float) * dim);
    m->all = malloc(sizeof(float) * 3 * dim);
    m->score = malloc(sizeof(float) * ctx);
    m->g = malloc(sizeof(float) * ff);
    m->u = malloc(sizeof(float) * ff);
    m->qx = malloc(wide);
    if (!m->layer || !m->cos || !m->sin || !m->keys || !m->values || !m->x || !m->n || !m->tmp
            || !m->mixed || !m->all || !m->score || !m->g || !m->u || !m->qx) return 0;
    for (int p = 0; p < ctx; p++) {
        for (int i = 0; i < m->head / 2; i++) {
            double angle = p * pow(10000.0, -2.0 * i / m->head);
            m->cos[p * (m->head / 2) + i] = (float) cos(angle);
            m->sin[p * (m->head / 2) + i] = (float) sin(angle);
        }
    }
    return (jlong) (intptr_t) m;
}

/* which: -1 the embedding, else layer * 5 + (qkv, out, gate, up, down) */
API(void, matrix)(JNIEnv *env, jclass c, jlong handle, jint which, jint rows, jint cols,
                  jfloatArray scale, jbyteArray q) {
    Model *m = (Model *) (intptr_t) handle;
    Matrix *into = &m->emb;
    if (which >= 0) {
        Layer *l = &m->layer[which / 5];
        Matrix *all[] = {&l->qkv, &l->out, &l->gate, &l->up, &l->down};
        into = all[which % 5];
    }
    into->rows = rows, into->cols = cols;
    into->scale = malloc(sizeof(float) * rows);
    into->q = malloc((size_t) rows * cols);
    (*env)->GetFloatArrayRegion(env, scale, 0, rows, into->scale);
    (*env)->GetByteArrayRegion(env, q, 0, rows * cols, into->q);
}

/* which: -1 the last norm, else layer * 2 + (first, second) */
API(void, norm)(JNIEnv *env, jclass c, jlong handle, jint which, jfloatArray weight) {
    Model *m = (Model *) (intptr_t) handle;
    float *v = malloc(sizeof(float) * m->dim);
    (*env)->GetFloatArrayRegion(env, weight, 0, m->dim, v);
    if (which < 0) m->norm = v;
    else if (which % 2 == 0) m->layer[which / 2].norm1 = v;
    else m->layer[which / 2].norm2 = v;
}

API(jfloatArray, step)(JNIEnv *env, jclass c, jlong handle, jint token, jint pos) {
    Model *m = (Model *) (intptr_t) handle;
    if (token < 0 || token >= m->vocab || pos < 0 || pos >= m->ctx) return NULL;
    step(m, token, pos);
    jfloatArray out = (*env)->NewFloatArray(env, m->dim);
    if (out) (*env)->SetFloatArrayRegion(env, out, 0, m->dim, m->x);
    return out;
}

API(jfloatArray, logits)(JNIEnv *env, jclass c, jlong handle, jfloatArray state) {
    Model *m = (Model *) (intptr_t) handle;
    (*env)->GetFloatArrayRegion(env, state, 0, m->dim, m->x);
    normalize(m->x, m->norm, m->n, m->dim);
    float *scores = malloc(sizeof(float) * m->vocab);
    times(m, &m->emb, m->n, scores);
    jfloatArray out = (*env)->NewFloatArray(env, m->vocab);
    if (out) (*env)->SetFloatArrayRegion(env, out, 0, m->vocab, scores);
    free(scores);
    return out;
}

static void drop(Matrix *m) { free(m->q); free(m->scale); }

API(void, free)(JNIEnv *env, jclass c, jlong handle) {
    Model *m = (Model *) (intptr_t) handle;
    drop(&m->emb);
    for (int i = 0; i < m->layers; i++) {
        Layer *l = &m->layer[i];
        drop(&l->qkv), drop(&l->out), drop(&l->gate), drop(&l->up), drop(&l->down);
        free(l->norm1), free(l->norm2);
    }
    free(m->layer), free(m->norm), free(m->cos), free(m->sin), free(m->keys), free(m->values);
    free(m->x), free(m->n), free(m->tmp), free(m->mixed), free(m->all), free(m->score);
    free(m->g), free(m->u), free(m->qx), free(m);
}
