package io.imager.arm.color;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Generates categorical overlay palettes that maximize perceptual separation.
 *
 * <p>Candidates are sRGB colors restricted to a lightness/chroma band that stays
 * visible on grayscale SEM backgrounds. A farthest-point search followed by
 * single-swap local search maximizes the minimum pairwise CIEDE2000 distance
 * (with mean pairwise distance as tie-breaker). The result is deterministic for
 * a given category count and cached.</p>
 */
public final class DistinctColorPalette {
    private static final int CHANNEL_STEP = 34;
    private static final double MIN_LIGHTNESS = 38.0;
    private static final double MAX_LIGHTNESS = 86.0;
    private static final double MIN_CHROMA = 32.0;
    private static final int SEED_RGB = 0x2563EB;
    private static final double TIE_EPS = 1e-9;
    private static final int MAX_LOCAL_SEARCH_PASSES = 50;
    private static final double INF = 1e30;

    private static final Candidate[] CANDIDATES = buildCandidates();
    private static final double[][] DISTANCES = buildDistanceMatrix(CANDIDATES);
    private static final ConcurrentMap<Integer, Palette> CACHE = new ConcurrentHashMap<Integer, Palette>();

    private DistinctColorPalette() {
    }

    /** Result of palette generation; colors are uppercase {@code #RRGGBB}. */
    public static final class Palette {
        private final List<String> colors;
        private final double minDeltaE00;
        private final double meanDeltaE00;

        Palette(List<String> colors, double minDeltaE00, double meanDeltaE00) {
            this.colors = Collections.unmodifiableList(new ArrayList<String>(colors));
            this.minDeltaE00 = minDeltaE00;
            this.meanDeltaE00 = meanDeltaE00;
        }

        public List<String> getColors() {
            return colors;
        }

        public double getMinDeltaE00() {
            return minDeltaE00;
        }

        public double getMeanDeltaE00() {
            return meanDeltaE00;
        }

        public int size() {
            return colors.size();
        }
    }

    /**
     * Returns a deterministic palette of {@code count} maximally separated colors.
     */
    public static Palette forCategoryCount(int count) {
        if (count <= 0) {
            return new Palette(Collections.<String>emptyList(), 0.0, 0.0);
        }
        Palette cached = CACHE.get(count);
        if (cached != null) {
            return cached;
        }
        Palette generated = generate(count);
        Palette existing = CACHE.putIfAbsent(count, generated);
        return existing != null ? existing : generated;
    }

    private static Palette generate(int count) {
        if (count > CANDIDATES.length) {
            return generateFallback(count);
        }
        int[] selected = selectCandidates(count);
        List<String> colors = new ArrayList<String>(count);
        for (int idx : selected) {
            Candidate c = CANDIDATES[idx];
            colors.add(toHex(c.r, c.g, c.b));
        }
        double[] score = score(selected);
        double min = count >= 2 ? score[0] : 0.0;
        double mean = count >= 2 ? score[1] / (count * (count - 1) / 2.0) : 0.0;
        return new Palette(colors, min, mean);
    }

    private static int[] selectCandidates(int count) {
        int m = CANDIDATES.length;
        int[] selected = new int[count];
        boolean[] used = new boolean[m];

        double[] seedLab = rgbToLab((SEED_RGB >> 16) & 0xFF, (SEED_RGB >> 8) & 0xFF, SEED_RGB & 0xFF);
        int seed = 0;
        double seedDistance = Double.POSITIVE_INFINITY;
        for (int i = 0; i < m; i++) {
            double d = deltaE2000(CANDIDATES[i].lab, seedLab);
            if (d < seedDistance - TIE_EPS) {
                seedDistance = d;
                seed = i;
            }
        }
        selected[0] = seed;
        used[seed] = true;

        double[] nearest = new double[m];
        for (int i = 0; i < m; i++) {
            nearest[i] = DISTANCES[i][seed];
        }
        for (int k = 1; k < count; k++) {
            int best = -1;
            for (int i = 0; i < m; i++) {
                if (!used[i] && (best < 0 || nearest[i] > nearest[best] + TIE_EPS)) {
                    best = i;
                }
            }
            selected[k] = best;
            used[best] = true;
            for (int i = 0; i < m; i++) {
                double d = DISTANCES[i][best];
                if (d < nearest[i]) {
                    nearest[i] = d;
                }
            }
        }

        if (count > 1) {
            improveBySwaps(selected, used);
        }
        return selected;
    }

    private static void improveBySwaps(int[] selected, boolean[] used) {
        int n = selected.length;
        int m = CANDIDATES.length;
        double[] current = score(selected);
        for (int pass = 0; pass < MAX_LOCAL_SEARCH_PASSES; pass++) {
            boolean changed = false;
            for (int pos = 0; pos < n; pos++) {
                int[] others = new int[n - 1];
                int oi = 0;
                for (int i = 0; i < n; i++) {
                    if (i != pos) {
                        others[oi++] = selected[i];
                    }
                }
                double[] base = score(others);
                double baseMin = others.length >= 2 ? base[0] : INF;
                double baseTotal = base[1];
                int bestCandidate = selected[pos];
                double bestMin = current[0];
                double bestTotal = current[1];
                for (int c = 0; c < m; c++) {
                    if (used[c]) {
                        continue;
                    }
                    double minToOthers = INF;
                    double totalToOthers = 0.0;
                    for (int o : others) {
                        double d = DISTANCES[c][o];
                        if (d < minToOthers) {
                            minToOthers = d;
                        }
                        totalToOthers += d;
                    }
                    double candidateMin = Math.min(baseMin, minToOthers);
                    double candidateTotal = baseTotal + totalToOthers;
                    if (candidateMin > bestMin + TIE_EPS
                            || (Math.abs(candidateMin - bestMin) <= TIE_EPS && candidateTotal > bestTotal + TIE_EPS)) {
                        bestMin = candidateMin;
                        bestTotal = candidateTotal;
                        bestCandidate = c;
                    }
                }
                if (bestCandidate != selected[pos]) {
                    used[selected[pos]] = false;
                    used[bestCandidate] = true;
                    selected[pos] = bestCandidate;
                    current[0] = bestMin;
                    current[1] = bestTotal;
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
    }

    private static double[] score(int[] selected) {
        int n = selected.length;
        if (n < 2) {
            return new double[]{n == 1 ? INF : 0.0, 0.0};
        }
        double min = Double.POSITIVE_INFINITY;
        double total = 0.0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < i; j++) {
                double d = DISTANCES[selected[i]][selected[j]];
                if (d < min) {
                    min = d;
                }
                total += d;
            }
        }
        return new double[]{min, total};
    }

    private static Palette generateFallback(int count) {
        List<Integer> rgbs = new ArrayList<Integer>(count);
        for (int i = 0; i < count; i++) {
            float hue = (float) (((i * 137.50776405) % 360.0) / 360.0);
            float sat = 0.72f + 0.18f * (i % 2);
            float bri = i % 3 == 0 ? 0.92f : (i % 3 == 1 ? 0.78f : 0.64f);
            rgbs.add(java.awt.Color.HSBtoRGB(hue, Math.min(1f, sat), bri) & 0xFFFFFF);
        }
        List<String> colors = new ArrayList<String>(count);
        double min = Double.POSITIVE_INFINITY;
        double total = 0.0;
        for (int i = 0; i < count; i++) {
            int rgb = rgbs.get(i);
            colors.add(toHex((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF));
            double[] labI = rgbToLab((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
            for (int j = 0; j < i; j++) {
                int other = rgbs.get(j);
                double d = deltaE2000(labI, rgbToLab((other >> 16) & 0xFF, (other >> 8) & 0xFF, other & 0xFF));
                if (d < min) {
                    min = d;
                }
                total += d;
            }
        }
        double mean = count >= 2 ? total / (count * (count - 1) / 2.0) : 0.0;
        return new Palette(colors, count >= 2 ? min : 0.0, mean);
    }

    /** CIEDE2000 color difference between two sRGB colors encoded as 0xRRGGBB. */
    public static double deltaE2000(int rgb1, int rgb2) {
        return deltaE2000(
                rgbToLab((rgb1 >> 16) & 0xFF, (rgb1 >> 8) & 0xFF, rgb1 & 0xFF),
                rgbToLab((rgb2 >> 16) & 0xFF, (rgb2 >> 8) & 0xFF, rgb2 & 0xFF));
    }

    /** CIELAB (D65) coordinates of an sRGB color. */
    public static double[] rgbToLab(int r, int g, int b) {
        double rl = linearize(r / 255.0);
        double gl = linearize(g / 255.0);
        double bl = linearize(b / 255.0);
        double x = (0.4124564 * rl + 0.3575761 * gl + 0.1804375 * bl) / 0.95047;
        double y = 0.2126729 * rl + 0.7151522 * gl + 0.0721750 * bl;
        double z = (0.0193339 * rl + 0.1191920 * gl + 0.9503041 * bl) / 1.08883;
        double fx = labF(x);
        double fy = labF(y);
        double fz = labF(z);
        return new double[]{116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz)};
    }

    private static double linearize(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double labF(double t) {
        final double delta = 6.0 / 29.0;
        return t > delta * delta * delta ? Math.cbrt(t) : t / (3.0 * delta * delta) + 4.0 / 29.0;
    }

    private static double deltaE2000(double[] lab1, double[] lab2) {
        double l1 = lab1[0], a1 = lab1[1], b1 = lab1[2];
        double l2 = lab2[0], a2 = lab2[1], b2 = lab2[2];
        double c1 = Math.hypot(a1, b1);
        double c2 = Math.hypot(a2, b2);
        double cBar = (c1 + c2) / 2.0;
        double cBar7 = Math.pow(cBar, 7.0);
        double g = 0.5 * (1.0 - Math.sqrt(cBar7 / (cBar7 + Math.pow(25.0, 7.0))));
        double a1p = (1.0 + g) * a1;
        double a2p = (1.0 + g) * a2;
        double c1p = Math.hypot(a1p, b1);
        double c2p = Math.hypot(a2p, b2);
        double h1p = hueDegrees(a1p, b1);
        double h2p = hueDegrees(a2p, b2);

        double dLp = l2 - l1;
        double dCp = c2p - c1p;
        double dhp;
        if (c1p * c2p == 0.0) {
            dhp = 0.0;
        } else if (Math.abs(h2p - h1p) <= 180.0) {
            dhp = h2p - h1p;
        } else if (h2p - h1p > 180.0) {
            dhp = h2p - h1p - 360.0;
        } else {
            dhp = h2p - h1p + 360.0;
        }
        double dHp = 2.0 * Math.sqrt(c1p * c2p) * Math.sin(Math.toRadians(dhp / 2.0));

        double lBarP = (l1 + l2) / 2.0;
        double cBarP = (c1p + c2p) / 2.0;
        double hBarP;
        if (c1p * c2p == 0.0) {
            hBarP = h1p + h2p;
        } else if (Math.abs(h1p - h2p) <= 180.0) {
            hBarP = (h1p + h2p) / 2.0;
        } else if (h1p + h2p < 360.0) {
            hBarP = (h1p + h2p + 360.0) / 2.0;
        } else {
            hBarP = (h1p + h2p - 360.0) / 2.0;
        }

        double t = 1.0
                - 0.17 * Math.cos(Math.toRadians(hBarP - 30.0))
                + 0.24 * Math.cos(Math.toRadians(2.0 * hBarP))
                + 0.32 * Math.cos(Math.toRadians(3.0 * hBarP + 6.0))
                - 0.20 * Math.cos(Math.toRadians(4.0 * hBarP - 63.0));
        double dTheta = 30.0 * Math.exp(-Math.pow((hBarP - 275.0) / 25.0, 2.0));
        double cBarP7 = Math.pow(cBarP, 7.0);
        double rc = 2.0 * Math.sqrt(cBarP7 / (cBarP7 + Math.pow(25.0, 7.0)));
        double sl = 1.0 + (0.015 * Math.pow(lBarP - 50.0, 2.0)) / Math.sqrt(20.0 + Math.pow(lBarP - 50.0, 2.0));
        double sc = 1.0 + 0.045 * cBarP;
        double sh = 1.0 + 0.015 * cBarP * t;
        double rt = -Math.sin(Math.toRadians(2.0 * dTheta)) * rc;
        double dl = dLp / sl;
        double dc = dCp / sc;
        double dh = dHp / sh;
        return Math.sqrt(dl * dl + dc * dc + dh * dh + rt * dc * dh);
    }

    private static double hueDegrees(double a, double b) {
        if (a == 0.0 && b == 0.0) {
            return 0.0;
        }
        double h = Math.toDegrees(Math.atan2(b, a)) % 360.0;
        return h < 0.0 ? h + 360.0 : h;
    }

    private static Candidate[] buildCandidates() {
        int[] levels = new int[9];
        int idx = 0;
        for (int v = 0; v <= 255 && idx < 8; v += CHANNEL_STEP) {
            levels[idx++] = v;
        }
        levels[idx] = 255;
        List<Candidate> out = new ArrayList<Candidate>();
        for (int ri = 0; ri < levels.length; ri++) {
            for (int gi = 0; gi < levels.length; gi++) {
                for (int bi = 0; bi < levels.length; bi++) {
                    int r = levels[ri], g = levels[gi], b = levels[bi];
                    double[] lab = rgbToLab(r, g, b);
                    double chroma = Math.hypot(lab[1], lab[2]);
                    if (lab[0] >= MIN_LIGHTNESS && lab[0] <= MAX_LIGHTNESS && chroma >= MIN_CHROMA) {
                        out.add(new Candidate(r, g, b, lab));
                    }
                }
            }
        }
        return out.toArray(new Candidate[out.size()]);
    }

    private static double[][] buildDistanceMatrix(Candidate[] candidates) {
        int m = candidates.length;
        double[][] d = new double[m][m];
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < i; j++) {
                double delta = deltaE2000(candidates[i].lab, candidates[j].lab);
                d[i][j] = delta;
                d[j][i] = delta;
            }
        }
        return d;
    }

    private static String toHex(int r, int g, int b) {
        return String.format("#%02X%02X%02X", r, g, b);
    }

    private static final class Candidate {
        final int r, g, b;
        final double[] lab;

        Candidate(int r, int g, int b, double[] lab) {
            this.r = r;
            this.g = g;
            this.b = b;
            this.lab = lab;
        }
    }
}
