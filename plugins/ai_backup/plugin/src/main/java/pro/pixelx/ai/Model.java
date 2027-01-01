package pro.pixelx.ai;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Runs the transformer one token at a time and keeps the keys and values of earlier tokens, so
 * that typing on does not recompute the file. The Python twin is pxai/model.py.
 */
final class Model {
    final int vocab, dim, layers, heads, ff, ctx;
    final Tokenizer tokenizer;
    private final float[][] emb;
    private final float[][][] qkv, out, gate, up, down;
    private final float[][] norm1, norm2;
    private final float[] norm;
    private final float[][] cos, sin;
    private final float[][][] keys, values; // [layer][position]
    private final int head;
    private long nativeModel;               // 0: computed in Java

    Model(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream, 1 << 16));
        byte[] magic = new byte[4];
        in.readFully(magic);
        if (!"PXAI".equals(new String(magic, "US-ASCII")) || readInt(in) != 1) {
            throw new IOException("Not a PixelX AI model of version 1");
        }
        vocab = readInt(in);
        dim = readInt(in);
        layers = readInt(in);
        heads = readInt(in);
        ff = readInt(in);
        ctx = readInt(in);
        head = dim / heads;
        int[][] merges = new int[vocab - 128][2];
        ByteBuffer m = read(in, merges.length * 4);
        for (int[] pair : merges) {
            pair[0] = m.getShort() & 0xffff;
            pair[1] = m.getShort() & 0xffff;
        }
        tokenizer = new Tokenizer(merges);
        if (Native.LOADED) {
            nativeModel = Native.create(vocab, dim, layers, heads, ff, ctx);
            if (nativeModel == 0) throw new IOException("Not enough memory for the model");
        }
        emb = matrix(in, -1);
        qkv = new float[layers][][];
        out = new float[layers][][];
        gate = new float[layers][][];
        up = new float[layers][][];
        down = new float[layers][][];
        norm1 = new float[layers][];
        norm2 = new float[layers][];
        for (int i = 0; i < layers; i++) {
            norm1[i] = norm(in, i * 2);
            qkv[i] = matrix(in, i * 5);
            out[i] = matrix(in, i * 5 + 1);
            norm2[i] = norm(in, i * 2 + 1);
            gate[i] = matrix(in, i * 5 + 2);
            up[i] = matrix(in, i * 5 + 3);
            down[i] = matrix(in, i * 5 + 4);
        }
        norm = norm(in, -1);
        cos = new float[ctx][head / 2];
        sin = new float[ctx][head / 2];
        for (int p = 0; p < ctx; p++) {
            for (int i = 0; i < head / 2; i++) {
                double angle = p * Math.pow(10000.0, -2.0 * i / head);
                cos[p][i] = (float) Math.cos(angle);
                sin[p][i] = (float) Math.sin(angle);
            }
        }
        keys = nativeModel != 0 ? null : new float[layers][ctx][dim];
        values = nativeModel != 0 ? null : new float[layers][ctx][dim];
    }

    private static int readInt(DataInputStream in) throws IOException {
        return Integer.reverseBytes(in.readInt());
    }

    private static ByteBuffer read(DataInputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        in.readFully(b);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static float[] vector(DataInputStream in, int n) throws IOException {
        float[] v = new float[n];
        FloatBuffer f = read(in, n * 4).asFloatBuffer();
        f.get(v);
        return v;
    }

    private float[] norm(DataInputStream in, int which) throws IOException {
        float[] weight = vector(in, dim);
        if (nativeModel != 0) Native.norm(nativeModel, which, weight);
        return weight;
    }

    /** @return the weights as floats, or null when the C runner keeps them as they are */
    private float[][] matrix(DataInputStream in, int which) throws IOException {
        int rows = readInt(in), cols = readInt(in);
        float[] scale = vector(in, rows);
        if (nativeModel != 0) {
            byte[] all = new byte[rows * cols];
            in.readFully(all);
            Native.matrix(nativeModel, which, rows, cols, scale, all);
            return null;
        }
        float[][] m = new float[rows][cols];
        byte[] row = new byte[cols];
        for (int r = 0; r < rows; r++) {
            in.readFully(row);
            for (int c = 0; c < cols; c++) m[r][c] = row[c] * scale[r];
        }
        return m;
    }

    private static float dot(float[] a, float[] b, int from, int n) {
        float s0 = 0, s1 = 0, s2 = 0, s3 = 0;
        int i = 0;
        for (; i + 3 < n; i += 4) {
            s0 += a[i] * b[from + i];
            s1 += a[i + 1] * b[from + i + 1];
            s2 += a[i + 2] * b[from + i + 2];
            s3 += a[i + 3] * b[from + i + 3];
        }
        for (; i < n; i++) s0 += a[i] * b[from + i];
        return s0 + s1 + s2 + s3;
    }

    private static float[] times(float[][] m, float[] x) {
        float[] y = new float[m.length];
        for (int r = 0; r < m.length; r++) y[r] = dot(m[r], x, 0, x.length);
        return y;
    }

    private static float[] normalize(float[] x, float[] weight) {
        float sum = 0;
        for (float v : x) sum += v * v;
        float scale = (float) (1 / Math.sqrt(sum / x.length + 1e-6));
        float[] y = new float[x.length];
        for (int i = 0; i < x.length; i++) y[i] = x[i] * scale * weight[i];
        return y;
    }

    private void rotate(float[] v, int from, int pos) {
        for (int i = 0; i < head / 2; i++) {
            float a = v[from + 2 * i], b = v[from + 2 * i + 1];
            v[from + 2 * i] = a * cos[pos][i] - b * sin[pos][i];
            v[from + 2 * i + 1] = a * sin[pos][i] + b * cos[pos][i];
        }
    }

    /** Feeds the token at this position; all earlier positions must have been fed. */
    float[] step(int token, int pos) {
        if (nativeModel != 0) return Native.step(nativeModel, token, pos);
        float[] x = emb[token].clone();
        float[] query = new float[head];
        for (int l = 0; l < layers; l++) {
            float[] all = times(qkv[l], normalize(x, norm1[l]));
            for (int h = 0; h < heads; h++) {
                rotate(all, h * head, pos);
                rotate(all, dim + h * head, pos);
            }
            System.arraycopy(all, dim, keys[l][pos], 0, dim);
            System.arraycopy(all, 2 * dim, values[l][pos], 0, dim);
            float[] mixed = new float[dim];
            float[] score = new float[pos + 1];
            float scale = (float) (1 / Math.sqrt(head));
            for (int h = 0; h < heads; h++) {
                System.arraycopy(all, h * head, query, 0, head);
                float top = -Float.MAX_VALUE;
                for (int p = 0; p <= pos; p++) {
                    score[p] = dot(query, keys[l][p], h * head, head) * scale;
                    if (score[p] > top) top = score[p];
                }
                float sum = 0;
                for (int p = 0; p <= pos; p++) sum += score[p] = (float) Math.exp(score[p] - top);
                for (int p = 0; p <= pos; p++) {
                    float w = score[p] / sum;
                    float[] v = values[l][p];
                    for (int i = h * head; i < (h + 1) * head; i++) mixed[i] += w * v[i];
                }
            }
            float[] o = times(out[l], mixed);
            for (int i = 0; i < dim; i++) x[i] += o[i];
            float[] n = normalize(x, norm2[l]);
            float[] g = times(gate[l], n), u = times(up[l], n);
            for (int i = 0; i < ff; i++) g[i] = (float) (g[i] / (1 + Math.exp(-g[i]))) * u[i];
            float[] d = times(down[l], g);
            for (int i = 0; i < dim; i++) x[i] += d[i];
        }
        return x;
    }

    /** Frees the C runner's memory; the model cannot be used afterwards. */
    void close() {
        if (nativeModel != 0) Native.free(nativeModel);
        nativeModel = 0;
    }

    /** Scores of all tokens after the step that returned this state. */
    float[] logits(float[] state) {
        if (nativeModel != 0) return Native.logits(nativeModel, state);
        return times(emb, normalize(state, norm));
    }
}
