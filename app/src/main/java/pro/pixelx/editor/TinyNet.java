package pro.pixelx.editor;

import java.util.Random;

/** Small multilayer perceptron (inputs, 6 hidden, 1 output) trained by backpropagation. */
final class TinyNet {
    private final int in, hid = 6;
    private final double[][] w;
    private final double[] v = new double[7];

    TinyNet(int inputs) {
        in = inputs;
        w = new double[hid][in + 1];
        Random r = new Random(7);
        for (double[] row : w) for (int i = 0; i <= in; i++) row[i] = r.nextDouble() - 0.5;
        for (int i = 0; i <= hid; i++) v[i] = r.nextDouble() - 0.5;
    }

    private static double sig(double z) { return 1 / (1 + Math.exp(-z)); }

    private double forward(double[] x, double[] h) {
        double out = v[hid];
        for (int j = 0; j < hid; j++) {
            double z = w[j][in];
            for (int i = 0; i < in; i++) z += w[j][i] * x[i];
            h[j] = sig(z);
            out += v[j] * h[j];
        }
        return sig(out);
    }

    double predict(double[] x) { return forward(x, new double[hid]); }

    void train(double[] x, double y, double rate) {
        double[] h = new double[hid];
        double o = forward(x, h), d = (y - o) * o * (1 - o);
        for (int j = 0; j < hid; j++) {
            double dh = d * v[j] * h[j] * (1 - h[j]);
            v[j] += rate * d * h[j];
            for (int i = 0; i < in; i++) w[j][i] += rate * dh * x[i];
            w[j][in] += rate * dh;
        }
        v[hid] += rate * d;
    }

    String save() {
        StringBuilder s = new StringBuilder();
        for (double[] row : w) for (double d : row) s.append(d).append(',');
        for (double d : v) s.append(d).append(',');
        return s.toString();
    }

    void load(String s) {
        String[] p = s.split(",");
        if (p.length != hid * (in + 1) + v.length) return;
        int k = 0;
        for (double[] row : w) for (int i = 0; i < row.length; i++) row[i] = Double.parseDouble(p[k++]);
        for (int i = 0; i < v.length; i++) v[i] = Double.parseDouble(p[k++]);
    }
}
