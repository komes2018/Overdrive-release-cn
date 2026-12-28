package com.overdrive.app.overlay;

import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

/**
 * Shared high-visibility palette and auto-fit typography helpers used by both
 * {@link MessageOverlayService} (ACC ON parked overlay) and
 * {@link com.overdrive.app.surveillance.ScreenDeterrent} (ACC OFF SurfaceControl).
 */
public final class FullscreenMessageStyle {

    public static final float LINE_SPACING_MULT = 1.12f;

    private FullscreenMessageStyle() {}

    public static final class Palette {
        public final int bgColor;
        public final int borderColor;
        public final int badgeBgColor;
        public final int badgeTextColor;
        public final int pulseDotColor;
        public final int textColor;
        public final int subTextColor;
        public final int buttonBgColor;
        public final int buttonTextColor;
        public final String defaultTitleZh;

        private Palette(
                int bgColor,
                int borderColor,
                int badgeBgColor,
                int badgeTextColor,
                int pulseDotColor,
                int textColor,
                int subTextColor,
                int buttonBgColor,
                int buttonTextColor,
                String defaultTitleZh) {
            this.bgColor = bgColor;
            this.borderColor = borderColor;
            this.badgeBgColor = badgeBgColor;
            this.badgeTextColor = badgeTextColor;
            this.pulseDotColor = pulseDotColor;
            this.textColor = textColor;
            this.subTextColor = subTextColor;
            this.buttonBgColor = buttonBgColor;
            this.buttonTextColor = buttonTextColor;
            this.defaultTitleZh = defaultTitleZh;
        }

        /**
         * Map message severity to a high-contrast exterior-legible palette.
         * Defaults to safety yellow + jet black (14.3:1 contrast ratio).
         */
        public static Palette forSeverity(String severity) {
            String s = severity == null ? "warning" : severity.trim().toLowerCase();
            switch (s) {
                case "alert":
                case "danger":
                    return new Palette(
                            0xFFC62828,
                            0xFFFFCDD2,
                            0xFF7F0000,
                            0xFFFFFFFF,
                            0xFFFFD600,
                            0xFFFFFFFF,
                            0xE6FFFFFF,
                            0x44000000,
                            0xFFFFFFFF,
                            "紧急警示提醒");
                case "info":
                    return new Palette(
                            0xFF0B57D0,
                            0xFFBBDEFB,
                            0xFF073A8C,
                            0xFFFFFFFF,
                            0xFF69F0AE,
                            0xFFFFFFFF,
                            0xE6FFFFFF,
                            0x44000000,
                            0xFFFFFFFF,
                            "车主温馨提示");
                case "warning":
                default:
                    return new Palette(
                            0xFFFFD600,
                            0xFF111111,
                            0xFF111111,
                            0xFFFFD600,
                            0xFFFF3D00,
                            0xFF0A0A0A,
                            0xCC111111,
                            0xFF141414,
                            0xFFFFD600,
                            "车主远程喊话");
            }
        }
    }

    /**
     * Binary-search the largest text size (px) whose centered {@link StaticLayout}
     * fits inside {@code availWidthPx x availHeightPx}.
     */
    public static float computeBestTextSizePx(
            String text,
            TextPaint basePaint,
            int availWidthPx,
            int availHeightPx,
            float minPx,
            float maxPx) {
        if (text == null || text.isEmpty() || basePaint == null
                || availWidthPx <= 0 || availHeightPx <= 0) {
            return Math.max(1f, minPx);
        }
        float safeMin = Math.max(1f, Math.min(minPx, maxPx));
        float safeMax = Math.max(safeMin, maxPx);
        float lo = safeMin;
        float hi = safeMax;
        float best = safeMin;
        TextPaint probe = new TextPaint(basePaint);

        for (int i = 0; i < 14; i++) {
            float mid = (lo + hi) * 0.5f;
            probe.setTextSize(mid);
            StaticLayout layout = buildCenteredLayout(text, probe, availWidthPx);
            boolean fits = layout.getHeight() <= availHeightPx;
            if (fits) {
                int lineCount = layout.getLineCount();
                for (int line = 0; line < lineCount; line++) {
                    if (layout.getLineWidth(line) > availWidthPx + 1f) {
                        fits = false;
                        break;
                    }
                }
            }
            if (fits) {
                best = mid;
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return Math.max(safeMin, best);
    }

    /** Build a centered {@link StaticLayout} matching the sizing calculation exactly. */
    public static StaticLayout buildCenteredLayout(
            String text, TextPaint paint, int availWidthPx) {
        int safeWidth = Math.max(1, availWidthPx);
        String safeText = text == null ? "" : text;
        return StaticLayout.Builder
                .obtain(safeText, 0, safeText.length(), paint, safeWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setLineSpacing(0f, LINE_SPACING_MULT)
                .build();
    }
}
