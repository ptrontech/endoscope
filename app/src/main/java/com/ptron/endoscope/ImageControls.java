package com.ptron.endoscope;

import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import com.serenegiant.usb.UVCControl;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Réglages image matériels (UVC) : luminosité, contraste, netteté, etc.
 * Seuls les réglages réellement proposés par la caméra sont affichés.
 * Les valeurs sont mémorisées et réappliquées à chaque branchement.
 */
class ImageControls {

    private static final int ACCENT = 0xFF2EE6C5;
    private static final int TEXT = 0xFFF3F5F7;

    abstract static class Ctl {
        final String key, label;
        int min, max, def;

        Ctl(String key, String label) {
            this.key = key;
            this.label = label;
        }

        abstract boolean supported(UVCControl c);
        abstract int[] limits(UVCControl c);
        abstract int get(UVCControl c);
        abstract void set(UVCControl c, int v);
    }

    private final List<Ctl> all = new ArrayList<>();
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    ImageControls(SharedPreferences prefs) {
        this.prefs = prefs;
        all.add(new Ctl("brightness", "Luminosité") {
            boolean supported(UVCControl c) { return c.isBrightnessEnable(); }
            int[] limits(UVCControl c) { return c.updateBrightnessLimit(); }
            int get(UVCControl c) { return c.getBrightness(); }
            void set(UVCControl c, int v) { c.setBrightness(v); }
        });
        all.add(new Ctl("contrast", "Contraste") {
            boolean supported(UVCControl c) { return c.isContrastEnable(); }
            int[] limits(UVCControl c) { return c.updateContrastLimit(); }
            int get(UVCControl c) { return c.getContrast(); }
            void set(UVCControl c, int v) { c.setContrast(v); }
        });
        all.add(new Ctl("sharpness", "Netteté") {
            boolean supported(UVCControl c) { return c.isSharpnessEnable(); }
            int[] limits(UVCControl c) { return c.updateSharpnessLimit(); }
            int get(UVCControl c) { return c.getSharpness(); }
            void set(UVCControl c, int v) { c.setSharpness(v); }
        });
        all.add(new Ctl("saturation", "Couleurs") {
            boolean supported(UVCControl c) { return c.isSaturationEnable(); }
            int[] limits(UVCControl c) { return c.updateSaturationLimit(); }
            int get(UVCControl c) { return c.getSaturation(); }
            void set(UVCControl c, int v) { c.setSaturation(v); }
        });
        all.add(new Ctl("gamma", "Ombres (gamma)") {
            boolean supported(UVCControl c) { return c.isGammaEnable(); }
            int[] limits(UVCControl c) { return c.updateGammaLimit(); }
            int get(UVCControl c) { return c.getGamma(); }
            void set(UVCControl c, int v) { c.setGamma(v); }
        });
        all.add(new Ctl("gain", "Gain (zones sombres)") {
            boolean supported(UVCControl c) { return c.isGainEnable(); }
            int[] limits(UVCControl c) { return c.updateGainLimit(); }
            int get(UVCControl c) { return c.getGain(); }
            void set(UVCControl c, int v) { c.setGain(v); }
        });
        all.add(new Ctl("backlight", "Anti-reflets") {
            boolean supported(UVCControl c) { return c.isBacklightCompEnable(); }
            int[] limits(UVCControl c) { return c.updateBacklightCompLimit(); }
            int get(UVCControl c) { return c.getBacklightComp(); }
            void set(UVCControl c, int v) { c.setBacklightComp(v); }
        });
        all.add(new Ctl("wb", "Teinte (chaud / froid)") {
            boolean supported(UVCControl c) { return c.isWhiteBalanceEnable(); }
            int[] limits(UVCControl c) { return c.updateWhiteBalanceLimit(); }
            int get(UVCControl c) { return c.getWhiteBalance(); }
            void set(UVCControl c, int v) { c.setWhiteBalance(v); }
        });
        all.add(new Ctl("exposure", "Exposition") {
            boolean supported(UVCControl c) { return c.isExposureTimeAbsoluteEnable(); }
            int[] limits(UVCControl c) { return c.updateExposureTimeAbsoluteLimit(); }
            int get(UVCControl c) { return c.getExposureTimeAbsolute(); }
            void set(UVCControl c, int v) { c.setExposureTimeAbsolute(v); }
        });
    }

    private static boolean safeSupported(Ctl k, UVCControl c) {
        try {
            if (!k.supported(c)) return false;
            int[] l = k.limits(c);
            if (l == null || l.length < 3 || l[1] <= l[0]) return false;
            k.min = l[0];
            k.max = l[1];
            k.def = l[2];
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Réapplique les réglages mémorisés (au branchement). */
    void applySaved(final UVCControl c) {
        if (c == null) return;
        exec.execute(() -> {
            try {
                if (prefs.contains("ae_auto") && c.isAutoExposureModeEnable()) {
                    c.setExposureTimeAuto(prefs.getBoolean("ae_auto", true));
                }
            } catch (Throwable ignored) { }
            for (Ctl k : all) {
                String pk = "ctl_" + k.key;
                if (!prefs.contains(pk)) continue;
                try {
                    if (safeSupported(k, c)) k.set(c, clamp(prefs.getInt(pk, k.def), k.min, k.max));
                } catch (Throwable ignored) { }
            }
        });
    }

    /** Construit la liste de curseurs dans le panneau. */
    void buildInto(final LinearLayout list, final UVCControl c, final Runnable onEmpty) {
        list.removeAllViews();
        if (c == null) {
            onEmpty.run();
            return;
        }
        exec.execute(() -> {
            final List<Ctl> ok = new ArrayList<>();
            final List<Integer> values = new ArrayList<>();
            for (Ctl k : all) {
                if (safeSupported(k, c)) {
                    ok.add(k);
                    int v;
                    try { v = k.get(c); } catch (Throwable t) { v = k.def; }
                    values.add(clamp(v, k.min, k.max));
                }
            }
            boolean aeSupported = false, aeAuto = true;
            try {
                aeSupported = c.isAutoExposureModeEnable();
                if (aeSupported) aeAuto = c.isExposureTimeAuto();
            } catch (Throwable ignored) { }
            final boolean fAe = aeSupported, fAeAuto = aeAuto;
            ui.post(() -> {
                if (ok.isEmpty() && !fAe) {
                    onEmpty.run();
                    return;
                }
                SeekBar exposureBar = null;
                for (int i = 0; i < ok.size(); i++) {
                    SeekBar sb = addRow(list, c, ok.get(i), values.get(i));
                    if ("exposure".equals(ok.get(i).key)) exposureBar = sb;
                }
                if (fAe) addAutoExposure(list, c, fAeAuto, exposureBar);
            });
        });
    }

    private SeekBar addRow(LinearLayout list, final UVCControl c, final Ctl k, int value) {
        LinearLayout row = new LinearLayout(list.getContext());
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(list, 8), 0, dp(list, 4));

        LinearLayout head = new LinearLayout(list.getContext());
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = text(list, k.label, TEXT, 14);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(name, nlp);
        final TextView pct = text(list, pct(k, value), ACCENT, 13);
        pct.setGravity(Gravity.END);
        head.addView(pct);
        row.addView(head);

        final SeekBar sb = new SeekBar(list.getContext());
        sb.setMax(k.max - k.min);
        sb.setProgress(value - k.min);
        sb.setProgressTintList(ColorStateList.valueOf(ACCENT));
        sb.setThumbTintList(ColorStateList.valueOf(ACCENT));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                final int v = p + k.min;
                pct.setText(pct(k, v));
                prefs.edit().putInt("ctl_" + k.key, v).apply();
                exec.execute(() -> { try { k.set(c, v); } catch (Throwable ignored) { } });
            }

            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        row.addView(sb, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(list, 32)));
        list.addView(row);
        return sb;
    }

    private void addAutoExposure(LinearLayout list, final UVCControl c, boolean auto, final SeekBar exposureBar) {
        final Switch sw = new Switch(list.getContext());
        sw.setText("Exposition automatique");
        sw.setTextColor(TEXT);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sw.setChecked(auto);
        sw.setThumbTintList(ColorStateList.valueOf(auto ? ACCENT : Color.LTGRAY));
        sw.setTrackTintList(ColorStateList.valueOf(0x552EE6C5));
        sw.setPadding(0, dp(list, 10), 0, dp(list, 6));
        if (exposureBar != null) exposureBar.setEnabled(!auto);
        sw.setOnCheckedChangeListener((b, on) -> {
            sw.setThumbTintList(ColorStateList.valueOf(on ? ACCENT : Color.LTGRAY));
            if (exposureBar != null) exposureBar.setEnabled(!on);
            prefs.edit().putBoolean("ae_auto", on).apply();
            exec.execute(() -> { try { c.setExposureTimeAuto(on); } catch (Throwable ignored) { } });
        });
        list.addView(sw, 0);
    }

    /** Remet tous les réglages d'usine de la caméra. */
    void resetAll(final UVCControl c, final Runnable done) {
        SharedPreferences.Editor e = prefs.edit();
        for (Ctl k : all) e.remove("ctl_" + k.key);
        e.remove("ae_auto").apply();
        if (c == null) {
            ui.post(done);
            return;
        }
        exec.execute(() -> {
            try { if (c.isAutoExposureModeEnable()) c.setExposureTimeAuto(true); } catch (Throwable ignored) { }
            for (Ctl k : all) {
                try { if (safeSupported(k, c)) k.set(c, k.def); } catch (Throwable ignored) { }
            }
            ui.post(done);
        });
    }

    private static String pct(Ctl k, int v) {
        int range = k.max - k.min;
        if (range <= 0) return "";
        return Math.round((v - k.min) * 100f / range) + " %";
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static TextView text(View parent, String s, int color, int sp) {
        TextView t = new TextView(parent.getContext());
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private static int dp(View v, int dp) {
        return Math.round(dp * v.getResources().getDisplayMetrics().density);
    }

    void shutdown() {
        exec.shutdown();
    }
}
