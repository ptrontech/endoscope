package com.ptron.endoscope;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * « Photo nette » : fusion de plusieurs images (multi-frame).
 * 1. choisit l'image la plus nette comme référence
 * 2. aligne chaque image sur la référence (décalage au sous-pixel près)
 * 3. rejette les images floues / trop différentes
 * 4. accumule sur une grille 2× (shift-and-add) : moins de grain + plus de détail
 * 5. légère accentuation de la netteté
 * Pur Java (aucune dépendance Android) pour pouvoir être testé sur PC.
 */
final class Stacker {

    static final class Result {
        final int[] argb;
        final int width, height, framesUsed;

        Result(int[] argb, int width, int height, int framesUsed) {
            this.argb = argb;
            this.width = width;
            this.height = height;
            this.framesUsed = framesUsed;
        }
    }

    private Stacker() { }

    /** frames : pixels ARGB, toutes de taille w×h. scale : 1 (débruitage) ou 2 (débruitage + 2×). */
    static Result stack(List<int[]> frames, int w, int h, int scale) {
        int n = frames.size();
        if (n == 0) throw new IllegalArgumentException("no frame");

        // luminance de chaque image
        List<int[]> lum = new ArrayList<>(n);
        for (int[] f : frames) lum.add(luma(f));

        // référence = image la plus nette
        int ref = 0;
        long best = -1;
        for (int i = 0; i < n; i++) {
            long s = sharpness(lum.get(i), w, h);
            if (s > best) { best = s; ref = i; }
        }

        int[] rl = lum.get(ref);
        int sw = w / 4, sh = h / 4;
        int[] rSmall = downscale4(rl, w, h);

        float[] sx = new float[n], sy = new float[n], err = new float[n];
        for (int i = 0; i < n; i++) {
            if (i == ref) { err[i] = 0; continue; }
            float[] r = align(rl, rSmall, lum.get(i), w, h, sw, sh);
            sx[i] = r[0];
            sy[i] = r[1];
            err[i] = r[2];
        }

        // rejet des images mal alignées (bougé, flou)
        float[] sorted = new float[n - 1];
        int k = 0;
        for (int i = 0; i < n; i++) if (i != ref) sorted[k++] = err[i];
        Arrays.sort(sorted);
        float median = sorted.length > 0 ? sorted[sorted.length / 2] : 0;
        float limit = Math.max(6f, median * 1.6f);
        boolean[] keep = new boolean[n];
        int used = 0;
        for (int i = 0; i < n; i++) {
            keep[i] = (i == ref) || (err[i] <= limit && Math.abs(sx[i]) < w / 8f && Math.abs(sy[i]) < h / 8f);
            if (keep[i]) used++;
        }

        int W = w * scale, H = h * scale;
        float[] ar = new float[W * H], ag = new float[W * H], ab = new float[W * H], aw = new float[W * H];

        // accumulation sur la grille de sortie : chaque pixel source est réparti
        // avec un noyau « tente » de rayon = scale (équivaut à une interpolation
        // bilinéaire si les images ne bougent pas, et ajoute du détail si elles bougent)
        final float rad = scale;
        for (int i = 0; i < n; i++) {
            if (!keep[i]) continue;
            int[] f = frames.get(i);
            float ox = sx[i], oy = sy[i];
            for (int v = 0; v < h; v++) {
                float gy = scale * (v + 0.5f - oy) - 0.5f;
                int ya = (int) Math.ceil(gy - rad + 1e-4f), yb = (int) Math.floor(gy + rad - 1e-4f);
                if (yb < 0 || ya >= H) continue;
                ya = Math.max(ya, 0);
                yb = Math.min(yb, H - 1);
                int row = v * w;
                for (int u = 0; u < w; u++) {
                    float gx = scale * (u + 0.5f - ox) - 0.5f;
                    int xa = (int) Math.ceil(gx - rad + 1e-4f), xb = (int) Math.floor(gx + rad - 1e-4f);
                    if (xb < 0 || xa >= W) continue;
                    xa = Math.max(xa, 0);
                    xb = Math.min(xb, W - 1);
                    int c = f[row + u];
                    float r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    for (int y = ya; y <= yb; y++) {
                        float wy = 1f - Math.abs(y - gy) / rad;
                        int base = y * W;
                        for (int x = xa; x <= xb; x++) {
                            float wt = wy * (1f - Math.abs(x - gx) / rad);
                            if (wt <= 0) continue;
                            int p = base + x;
                            ar[p] += r * wt;
                            ag[p] += g * wt;
                            ab[p] += b * wt;
                            aw[p] += wt;
                        }
                    }
                }
            }
        }

        // trous éventuels comblés par la référence agrandie (poids faible)
        int[] refPx = frames.get(ref);
        int[] out = new int[W * H];
        final float prior = 0.02f;
        for (int y = 0; y < H; y++) {
            float sy0 = (y + 0.5f) / scale - 0.5f;
            int yy = clamp((int) Math.floor(sy0), 0, h - 1), yy1 = Math.min(h - 1, yy + 1);
            float fy = Math.max(0f, Math.min(1f, sy0 - yy));
            for (int x = 0; x < W; x++) {
                float sx0 = (x + 0.5f) / scale - 0.5f;
                int xx = clamp((int) Math.floor(sx0), 0, w - 1), xx1 = Math.min(w - 1, xx + 1);
                float fx = Math.max(0f, Math.min(1f, sx0 - xx));
                int c00 = refPx[yy * w + xx], c10 = refPx[yy * w + xx1], c01 = refPx[yy1 * w + xx], c11 = refPx[yy1 * w + xx1];
                float br = bil(c00 >> 16, c10 >> 16, c01 >> 16, c11 >> 16, fx, fy);
                float bg = bil(c00 >> 8, c10 >> 8, c01 >> 8, c11 >> 8, fx, fy);
                float bb = bil(c00, c10, c01, c11, fx, fy);
                int p = y * W + x;
                float wt = aw[p] + prior;
                int r = clamp(Math.round((ar[p] + br * prior) / wt), 0, 255);
                int g = clamp(Math.round((ag[p] + bg * prior) / wt), 0, 255);
                int b = clamp(Math.round((ab[p] + bb * prior) / wt), 0, 255);
                out[p] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }

        // accentuation douce (masque flou)
        out = unsharp(out, W, H, scale == 2 ? 0.7f : 0.45f);
        return new Result(out, W, H, used);
    }

    // ------------------------------------------------------------------ alignement

    /** Retourne {dx, dy, erreur} tel que ref(x,y) ≈ img(x+dx, y+dy). */
    private static float[] align(int[] ref, int[] refSmall, int[] img, int w, int h, int sw, int sh) {
        int[] small = downscale4(img, w, h);
        // 1) recherche grossière à 1/4 de résolution
        int R = 8, bx = 0, by = 0;
        long bestS = Long.MAX_VALUE;
        int m = R + 1;
        for (int dy = -R; dy <= R; dy++) {
            for (int dx = -R; dx <= R; dx++) {
                long s = 0;
                int cnt = 0;
                for (int y = m; y < sh - m; y++) {
                    int ry = y * sw, iy = (y + dy) * sw;
                    for (int x = m; x < sw - m; x++) {
                        s += Math.abs(refSmall[ry + x] - small[iy + x + dx]);
                        cnt++;
                    }
                }
                if (cnt > 0 && s < bestS) { bestS = s; bx = dx; by = dy; }
            }
        }
        // 2) affinage pleine résolution autour du résultat
        int cx = bx * 4, cy = by * 4, R2 = 4;
        int margin = Math.max(Math.abs(cx), Math.abs(cy)) + R2 + 2;
        float[][] sad = new float[2 * R2 + 1][2 * R2 + 1];
        float bestF = Float.MAX_VALUE;
        int fx = cx, fy = cy;
        for (int dy = -R2; dy <= R2; dy++) {
            for (int dx = -R2; dx <= R2; dx++) {
                float v = sadFull(ref, img, w, h, cx + dx, cy + dy, margin);
                sad[dy + R2][dx + R2] = v;
                if (v < bestF) { bestF = v; fx = cx + dx; fy = cy + dy; }
            }
        }
        // 3) sous-pixel (parabole)
        int ix = fx - cx + R2, iy = fy - cy + R2;
        float subx = 0, suby = 0;
        if (ix > 0 && ix < 2 * R2) subx = parabola(sad[iy][ix - 1], sad[iy][ix], sad[iy][ix + 1]);
        if (iy > 0 && iy < 2 * R2) suby = parabola(sad[iy - 1][ix], sad[iy][ix], sad[iy + 1][ix]);
        return new float[]{fx + subx, fy + suby, bestF};
    }

    private static float sadFull(int[] a, int[] b, int w, int h, int dx, int dy, int margin) {
        long s = 0;
        int cnt = 0;
        for (int y = margin; y < h - margin; y += 2) {
            int ay = y * w, by = (y + dy) * w;
            for (int x = margin; x < w - margin; x += 2) {
                s += Math.abs(a[ay + x] - b[by + x + dx]);
                cnt++;
            }
        }
        return cnt == 0 ? Float.MAX_VALUE : (float) s / cnt;
    }

    private static float parabola(float l, float c, float r) {
        float d = l - 2 * c + r;
        if (d <= 1e-6f) return 0;
        float o = 0.5f * (l - r) / d;
        return Math.max(-0.5f, Math.min(0.5f, o));
    }

    // ------------------------------------------------------------------ outils image

    private static float bil(int c00, int c10, int c01, int c11, float fx, float fy) {
        float a = (c00 & 255) * (1 - fx) + (c10 & 255) * fx;
        float b = (c01 & 255) * (1 - fx) + (c11 & 255) * fx;
        return a * (1 - fy) + b * fy;
    }

    private static int[] luma(int[] px) {
        int[] l = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            l[i] = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8;
        }
        return l;
    }

    private static long sharpness(int[] l, int w, int h) {
        long s = 0;
        for (int y = 1; y < h - 1; y += 2) {
            int r = y * w;
            for (int x = 1; x < w - 1; x += 2) {
                int gx = l[r + x + 1] - l[r + x - 1];
                int gy = l[r + w + x] - l[r - w + x];
                s += gx * gx + gy * gy;
            }
        }
        return s;
    }

    private static int[] downscale4(int[] l, int w, int h) {
        int sw = w / 4, sh = h / 4;
        int[] o = new int[sw * sh];
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                int s = 0;
                for (int j = 0; j < 4; j++) {
                    int r = (y * 4 + j) * w + x * 4;
                    s += l[r] + l[r + 1] + l[r + 2] + l[r + 3];
                }
                o[y * sw + x] = s >> 4;
            }
        }
        return o;
    }

    private static int[] unsharp(int[] px, int w, int h, float amount) {
        int[] blur = boxBlur3(boxBlur3(px, w, h), w, h);
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i], b = blur[i];
            int r = sharpenCh((c >> 16) & 255, (b >> 16) & 255, amount);
            int g = sharpenCh((c >> 8) & 255, (b >> 8) & 255, amount);
            int bl = sharpenCh(c & 255, b & 255, amount);
            out[i] = 0xFF000000 | (r << 16) | (g << 8) | bl;
        }
        return out;
    }

    private static int sharpenCh(int v, int b, float a) {
        int d = v - b;
        if (Math.abs(d) < 2) return v; // ne pas amplifier le grain résiduel
        return clamp(Math.round(v + a * d), 0, 255);
    }

    private static int[] boxBlur3(int[] px, int w, int h) {
        int[] out = new int[px.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int j = -1; j <= 1; j++) {
                    int yy = y + j;
                    if (yy < 0 || yy >= h) continue;
                    for (int i = -1; i <= 1; i++) {
                        int xx = x + i;
                        if (xx < 0 || xx >= w) continue;
                        int c = px[yy * w + xx];
                        r += (c >> 16) & 255;
                        g += (c >> 8) & 255;
                        b += c & 255;
                        n++;
                    }
                }
                out[y * w + x] = 0xFF000000 | ((r / n) << 16) | ((g / n) << 8) | (b / n);
            }
        }
        return out;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
