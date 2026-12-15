package com.hud.amusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

/**
 * Renders live Morphee Waze/Wyn traffic alerts and 70mai A500S ADAS distance gauges
 * onto the playing track's original album cover artwork (Cách 1), using an adaptive
 * center-safe layout so telemetry never clips on 1:1 full cards, rounded corners,
 * or half-height Android Auto notification splits.
 */
public final class HudOverlayRenderer {

    private HudOverlayRenderer() {
    }

    public static boolean hasLiveTelemetry(Context ctx) {
        long now = System.currentTimeMillis();
        TrafficShareManager.TrafficSnapshot tr = TrafficShareManager.get(ctx).getSnapshotCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(ctx).getSnapshotCopy();
        boolean trLive = tr.connected
                && (tr.updatedAtMs == 0L || (now - tr.updatedAtMs) < 12000L);
        boolean adLive = ad.enabled && (ad.streaming || ad.distanceM > 0);
        return trLive || adLive;
    }

    /**
     * Draws responsive, non-overlapping traffic and ADAS HUD cards inside an AA-safe region
     * (stays inside the middle 25%..75% horizontal band of 1:1 artwork so half-height
     * notification crops never cut off speed, limit, alert, or ADAS data).
     */
    public static void drawOverlayOnBitmap(Context ctx, Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        long now = System.currentTimeMillis();
        TrafficShareManager trMgr = TrafficShareManager.get(ctx);
        TrafficShareManager.TrafficSnapshot tr = trMgr.getSnapshotCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(ctx).getSnapshotCopy();

        boolean showTraffic = tr.connected
                && (tr.updatedAtMs == 0L || (now - tr.updatedAtMs) < 12000L);
        boolean showAdas = ad.enabled && (ad.streaming || ad.distanceM > 0);
        if (!showTraffic && !showAdas) return;

        int w = bmp.getWidth();
        int h = bmp.getHeight();
        boolean compactBand = h < w * 0.7f;

        // Safe zone guarantees visibility inside rounded corners AND middle 50% crop (when notifications shrink AA card)
        float safeLeft = w * (compactBand ? 0.055f : 0.06f);
        float safeRight = w * (compactBand ? 0.945f : 0.94f);
        float safeTop = h * (compactBand ? 0.11f : 0.30f);
        float safeBottom = h * (compactBand ? 0.89f : 0.70f);
        RectF safeBox = new RectF(safeLeft, safeTop, safeRight, safeBottom);

        boolean hasAlert = showTraffic && (tr.alertType > 0 || (tr.alertLabel != null && !tr.alertLabel.isEmpty()));
        Canvas c = new Canvas(bmp);
        drawSoftCenterScrim(c, w, safeBox);

        float gap = Math.max(8f, w * 0.016f);
        if (hasAlert) {
            float row1H = (safeBox.height() - gap) * 0.58f;
            RectF row1 = new RectF(safeBox.left, safeBox.top, safeBox.right, safeBox.top + row1H);
            RectF row2 = new RectF(safeBox.left, row1.bottom + gap, safeBox.right, safeBox.bottom);
            drawPrimaryTelemetryRow(c, row1, gap, showTraffic, showAdas, tr, ad);
            drawAlertBannerCard(c, row2, tr, trMgr.getAlertIconBitmapCopy());
        } else {
            float singleH = Math.min(safeBox.height() * 0.66f, compactBand ? h * 0.68f : h * 0.24f);
            float cy = safeBox.centerY();
            RectF row = new RectF(safeBox.left, cy - singleH / 2f, safeBox.right, cy + singleH / 2f);
            drawPrimaryTelemetryRow(c, row, gap, showTraffic, showAdas, tr, ad);
        }
    }

    /**
     * Renders 1:1 square & 2:1 band HUD artwork by compositing Waze/Wyn/A500S telemetry
     * cleanly onto the playing track's original album cover artwork (Cách 1).
     */
    public static byte[][] renderStandaloneCardJpegs(Context ctx, int sizePx) {
        int sqSize = Math.max(512, Math.min(800, sizePx));
        int bandW = sqSize;
        int bandH = sqSize / 2;

        Bitmap origCover = AutoBridge.get().getOriginalCoverBitmapCopy();
        try {
            Bitmap sqBmp = buildCoverCanvas(origCover, sqSize, sqSize);
            drawOverlayOnBitmap(ctx, sqBmp);
            byte[] sqBytes = toJpeg(sqBmp, 93);
            sqBmp.recycle();

            Bitmap bandBmp = buildCoverCanvas(origCover, bandW, bandH);
            drawOverlayOnBitmap(ctx, bandBmp);
            byte[] bandBytes = toJpeg(bandBmp, 91);
            bandBmp.recycle();

            return new byte[][]{sqBytes, bandBytes};
        } finally {
            if (origCover != null && !origCover.isRecycled()) {
                origCover.recycle();
            }
        }
    }

    private static Bitmap buildCoverCanvas(Bitmap orig, int outW, int outH) {
        Bitmap dst = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(dst);
        if (orig != null && !orig.isRecycled() && orig.getWidth() > 0 && orig.getHeight() > 0) {
            float srcW = orig.getWidth();
            float srcH = orig.getHeight();
            float scale = Math.max(outW / srcW, outH / srcH);
            float drawW = srcW * scale;
            float drawH = srcH * scale;
            float left = (outW - drawW) / 2f;
            float top = (outH - drawH) / 2f;
            RectF dstRect = new RectF(left, top, left + drawW, top + drawH);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(orig, null, dstRect, p);
        } else {
            Paint bg = new Paint();
            bg.setShader(new LinearGradient(
                    0f, 0f, outW, outH,
                    Color.rgb(22, 27, 42), Color.rgb(10, 12, 18),
                    Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, outW, outH, bg);
        }
        return dst;
    }

    private static void drawSoftCenterScrim(Canvas c, int w, RectF safeBox) {
        float topY = Math.max(0f, safeBox.top - 24f);
        float botY = safeBox.bottom + 24f;
        Paint p = new Paint();
        p.setShader(new LinearGradient(
                0f, topY, 0f, botY,
                new int[]{Color.TRANSPARENT, Color.argb(120, 6, 8, 14), Color.argb(120, 6, 8, 14), Color.TRANSPARENT},
                new float[]{0f, 0.22f, 0.78f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRect(0f, topY, w, botY, p);
    }

    private static void drawPrimaryTelemetryRow(
            Canvas c,
            RectF row,
            float gap,
            boolean showTraffic,
            boolean showAdas,
            TrafficShareManager.TrafficSnapshot tr,
            AdasA500sManager.AdasSnapshot ad
    ) {
        if (showTraffic && showAdas) {
            float leftW = (row.width() - gap) * 0.56f;
            RectF trRect = new RectF(row.left, row.top, row.left + leftW, row.bottom);
            RectF adRect = new RectF(trRect.right + gap, row.top, row.right, row.bottom);
            drawSpeedAndLimitCard(c, trRect, tr);
            drawAdasPill(c, adRect, ad);
        } else if (showTraffic) {
            drawSpeedAndLimitCard(c, row, tr);
        } else if (showAdas) {
            float adW = Math.min(row.width(), row.width() * 0.78f);
            float cx = row.centerX();
            drawAdasPill(c, new RectF(cx - adW / 2f, row.top, cx + adW / 2f, row.bottom), ad);
        }
    }

    private static void drawSpeedAndLimitCard(
            Canvas c,
            RectF rect,
            TrafficShareManager.TrafficSnapshot tr
    ) {
        drawCardShell(c, rect, tr.overspeed ? Color.rgb(255, 69, 58) : Color.argb(150, 255, 255, 255),
                tr.overspeed ? 3.2f : 2.2f, tr.overspeed ? Color.argb(228, 52, 12, 16) : Color.argb(218, 12, 16, 24));

        float pad = Math.max(10f, rect.height() * 0.13f);
        float x = rect.left + pad;
        float rightLim = rect.right - pad;
        float cy = rect.centerY();

        if (tr.speedLimitKmh > 0) {
            float rad = Math.min(rect.height() * 0.37f, rect.width() * 0.16f);
            drawSpeedLimitCircle(c, x + rad, cy, rad, tr.speedLimitKmh);
            x += rad * 2f + pad;
        }

        float availW = Math.max(24f, rightLim - x);
        String speedNum = tr.speedKmh >= 0 ? String.valueOf(tr.speedKmh) : "--";

        Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        numPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        numPaint.setColor(tr.overspeed ? Color.rgb(255, 92, 82) : Color.WHITE);

        Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        unitPaint.setColor(Color.rgb(185, 196, 212));

        // Reserve subtext space only when card is wide enough
        String sideInfo = "";
        if (tr.currentStreet != null && !tr.currentStreet.trim().isEmpty()) {
            sideInfo = tr.currentStreet.trim();
        } else if (tr.sourceLabel != null && !tr.sourceLabel.isEmpty()) {
            sideInfo = tr.sourceLabel;
        }

        boolean showSideColumn = availW > rect.height() * 1.65f && !sideInfo.isEmpty();
        float speedBlockMaxW = showSideColumn ? availW * 0.56f : availW;

        float numSize = fitTextSize(numPaint, speedNum, speedBlockMaxW * 0.66f, rect.height() * 0.56f, rect.height() * 0.28f);
        numPaint.setTextSize(numSize);
        float unitSize = Math.max(11f, numSize * 0.38f);
        unitPaint.setTextSize(unitSize);

        float numW = numPaint.measureText(speedNum);
        float unitW = unitPaint.measureText("km/h");
        if (numW + 6f + unitW > speedBlockMaxW) {
            float scale = speedBlockMaxW / (numW + 6f + unitW);
            numPaint.setTextSize(Math.max(14f, numSize * scale));
            unitPaint.setTextSize(Math.max(10f, unitSize * scale));
            numW = numPaint.measureText(speedNum);
        }

        Paint.FontMetrics fm = numPaint.getFontMetrics();
        float baseY = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(speedNum, x, baseY, numPaint);
        c.drawText("km/h", x + numW + 5f, baseY, unitPaint);

        if (showSideColumn) {
            float sx = x + speedBlockMaxW + pad * 0.7f;
            float sMaxW = Math.max(16f, rightLim - sx);
            Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG);
            sub.setColor(Color.rgb(198, 208, 224));
            float subSz = fitTextSize(sub, sideInfo, sMaxW, rect.height() * 0.23f, rect.height() * 0.16f);
            sub.setTextSize(subSz);
            Paint.FontMetrics sfm = sub.getFontMetrics();
            float sBaseY = cy - (sfm.ascent + sfm.descent) / 2f;
            c.drawText(trimToWidth(sideInfo, sMaxW, sub), sx, sBaseY, sub);
        }
    }

    private static void drawAlertBannerCard(
            Canvas c,
            RectF rect,
            TrafficShareManager.TrafficSnapshot tr,
            Bitmap alertIcon
    ) {
        drawCardShell(c, rect, Color.argb(175, 255, 204, 0), 2.2f, Color.argb(226, 16, 20, 30));

        float pad = Math.max(10f, rect.height() * 0.16f);
        float x = rect.left + pad;
        float cy = rect.centerY();

        if (alertIcon != null && !alertIcon.isRecycled()) {
            float sz = rect.height() * 0.72f;
            c.drawBitmap(alertIcon, null, new RectF(x, cy - sz / 2f, x + sz, cy + sz / 2f), null);
            x += sz + pad;
        }

        String distPrefix = (tr.alertDistanceM >= 0 && tr.alertDistanceM <= 1500) ? (tr.alertDistanceM + " m  •  ") : "";
        String label = tr.alertLabel != null ? tr.alertLabel.trim() : "";
        String msg = (distPrefix + label).trim();
        if (msg.isEmpty()) msg = "Cảnh báo phía trước";

        float maxW = Math.max(24f, rect.right - pad - x);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setColor(Color.rgb(255, 214, 51));
        float sz = fitTextSize(p, msg, maxW, rect.height() * 0.42f, rect.height() * 0.22f);
        p.setTextSize(sz);
        Paint.FontMetrics fm = p.getFontMetrics();
        float baseY = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(trimToWidth(msg, maxW, p), x, baseY, p);
    }

    private static void drawAdasPill(Canvas c, RectF rect, AdasA500sManager.AdasSnapshot ad) {
        int col = adasLevelColor(ad.level);
        int bgCol = ad.level == AdasA500sManager.LEVEL_TOO_CLOSE
                ? Color.argb(235, 95, 14, 18)
                : Color.argb(218, 12, 16, 24);
        drawCardShell(c, rect, col, ad.level == AdasA500sManager.LEVEL_TOO_CLOSE ? 3.4f : 2.3f, bgCol);

        float pad = Math.max(10f, rect.height() * 0.14f);
        float maxW = Math.max(20f, rect.width() - pad * 2f);

        Paint mainTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        mainTxt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        mainTxt.setColor(ad.distanceM > 0 ? col : Color.rgb(175, 185, 200));
        String distStr = ad.distanceM > 0 ? (ad.distanceM + "m") : "--m";
        float mainSz = fitTextSize(mainTxt, distStr, maxW, rect.height() * 0.42f, rect.height() * 0.24f);
        mainTxt.setTextSize(mainSz);
        c.drawText(distStr, rect.left + pad, rect.top + rect.height() * 0.46f, mainTxt);

        Paint subTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        subTxt.setColor(Color.rgb(220, 226, 236));
        String minStr = ad.minimumM > 0
                ? ("Min " + ad.minimumM + "m" + (ad.level == AdasA500sManager.LEVEL_TOO_CLOSE ? " !" : ""))
                : (ad.streaming ? "A500S OK" : "Chờ A500S");
        float subSz = fitTextSize(subTxt, minStr, maxW, rect.height() * 0.23f, rect.height() * 0.15f);
        subTxt.setTextSize(subSz);
        c.drawText(trimToWidth(minStr, maxW, subTxt), rect.left + pad, rect.top + rect.height() * 0.74f, subTxt);

        drawRulerBar(c, rect.left + pad, rect.bottom - rect.height() * 0.15f, maxW, 5f, ad, col);
    }

    private static void drawCardShell(Canvas c, RectF rect, int borderCol, float strokeW, int bgCol) {
        float r = Math.min(20f, rect.height() * 0.24f);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(bgCol);
        c.drawRoundRect(rect, r, r, bg);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(strokeW);
        border.setColor(borderCol);
        c.drawRoundRect(rect, r, r, border);
    }

    private static void drawSpeedLimitCircle(Canvas c, float cx, float cy, float rad, int limit) {
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.WHITE);
        c.drawCircle(cx, cy, rad, fill);

        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(4f, rad * 0.20f));
        ring.setColor(Color.rgb(225, 32, 32));
        c.drawCircle(cx, cy, rad * 0.88f, ring);

        Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
        num.setColor(Color.BLACK);
        num.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        num.setTextAlign(Paint.Align.CENTER);
        num.setTextSize(limit >= 100 ? rad * 0.78f : rad * 0.95f);
        Paint.FontMetrics fm = num.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(String.valueOf(limit), cx, baseline, num);
    }

    private static void drawRulerBar(Canvas c, float x, float y, float width, float barH, AdasA500sManager.AdasSnapshot ad, int col) {
        if (width <= 20f) return;
        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setColor(Color.argb(90, 255, 255, 255));
        c.drawRoundRect(new RectF(x, y, x + width, y + barH), barH / 2f, barH / 2f, track);

        int maxRef = ad.minimumM > 0 ? ad.minimumM * 2 : 120;
        if (ad.minimumM > 0) {
            Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
            tick.setColor(Color.WHITE);
            float midX = x + width * 0.5f;
            c.drawRect(midX - 1.5f, y - 3f, midX + 1.5f, y + barH + 3f, tick);
        }
        if (ad.distanceM > 0) {
            float frac = Math.max(0.04f, Math.min(1.0f, ad.distanceM / (float) maxRef));
            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            fill.setColor(col);
            c.drawRoundRect(new RectF(x, y, x + width * frac, y + barH), barH / 2f, barH / 2f, fill);
        }
    }

    private static int adasLevelColor(int level) {
        switch (level) {
            case AdasA500sManager.LEVEL_TOO_CLOSE:
                return Color.rgb(255, 59, 48);
            case AdasA500sManager.LEVEL_NEAR:
                return Color.rgb(255, 204, 0);
            case AdasA500sManager.LEVEL_SAFE:
                return Color.rgb(52, 199, 89);
            case AdasA500sManager.LEVEL_NO_GPS:
                return Color.rgb(90, 200, 250);
            default:
                return Color.rgb(174, 184, 200);
        }
    }

    private static float fitTextSize(Paint p, String s, float maxW, float maxSp, float minSp) {
        float sz = Math.max(minSp, maxSp);
        if (s == null || s.isEmpty() || maxW <= 4f) return sz;
        while (sz > minSp) {
            p.setTextSize(sz);
            if (p.measureText(s) <= maxW) return sz;
            sz -= 1.5f;
        }
        return minSp;
    }

    private static String trimToWidth(String s, float maxW, Paint p) {
        if (s == null || s.isEmpty() || maxW <= 8f) return "";
        int count = p.breakText(s, true, maxW, null);
        if (count >= s.length()) return s;
        return count > 1 ? (s.substring(0, count - 1) + "…") : "";
    }

    private static byte[] toJpeg(Bitmap bmp, int quality) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
        return bos.toByteArray();
    }
}
