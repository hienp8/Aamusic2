package com.hud.amusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;

/**
 * Renders Google-Maps-style Morphee speed-limit & current-speed circles + compact warning
 * icon & short distance ("40m") neatly in the top-right corner of the track's album art
 * (Cách 1), positioned inside the AA-safe intersection so it stays completely unobstructed
 * in fullscreen, Coolwalk split-screen, and 1/2-height notification shrinks — plus an optional
 * full-cover Speed Limit mode for bottom-bar minimization.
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

    public static void drawOverlayOnBitmap(Context ctx, Bitmap bmp, boolean fullLimitCover) {
        if (bmp == null || bmp.isRecycled()) return;
        long now = System.currentTimeMillis();
        TrafficShareManager trMgr = TrafficShareManager.get(ctx);
        TrafficShareManager.TrafficSnapshot tr = trMgr.getSnapshotCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(ctx).getSnapshotCopy();

        boolean showTraffic = tr.connected
                && (tr.updatedAtMs == 0L || (now - tr.updatedAtMs) < 12000L);
        boolean showAdas = ad.enabled && (ad.streaming || ad.distanceM > 0);
        if (!showTraffic && !showAdas) return;

        if (fullLimitCover) {
            drawFullSpeedLimitCover(bmp, tr, ad);
            return;
        }

        int w = bmp.getWidth();
        int h = bmp.getHeight();
        boolean compactBand = h < w * 0.7f;

        // Safe top-right cluster coordinates (large & legible for split-screen & mini thumbnail):
        // On 1:1 (640x640): y = 26%..55.6% sits inside AA 25%..75% half-height crop without clipping.
        // On 2:1 (640x320): y = 4%..58.9% stays cleanly in top-right without colliding with title/controls.
        float limitRad = compactBand ? h * 0.245f : w * 0.132f;
        float limitCx = compactBand ? w * 0.835f : w * 0.820f;
        float limitCy = compactBand ? h * 0.285f : h * 0.392f;

        float spdRad = limitRad * 0.62f;
        float spdCx = limitCx - limitRad * 0.78f;
        float spdCy = limitCy + limitRad * 0.62f;

        Canvas c = new Canvas(bmp);
        int speedVal = tr.speedKmh >= 0 ? tr.speedKmh : ad.speedKmh;
        boolean hasLimit = tr.speedLimitKmh > 0;
        boolean hasAlert = showTraffic && (tr.alertType > 0 || (tr.alertLabel != null && !tr.alertLabel.isEmpty()) || tr.alertDistanceM >= 0);

        float clusterLeft = limitCx - limitRad;
        if (speedVal >= 0 || showTraffic) {
            clusterLeft = Math.min(clusterLeft, spdCx - spdRad);
        }

        float minTopBound = compactBand ? h * 0.04f : h * 0.26f;
        float maxBotBound = compactBand ? h * 0.59f : h * 0.556f;
        float badgeTop = Math.max(minTopBound, limitCy - limitRad * 0.94f);
        float badgeBot = Math.min(maxBotBound, spdCy + spdRad * 0.94f);

        // Draw compact alert icon + short distance ("40m") directly left of speed circles
        if (hasAlert) {
            float badgeW = limitRad * 1.24f;
            float badgeRight = clusterLeft - Math.max(8f, limitRad * 0.14f);
            RectF alertRect = new RectF(badgeRight - badgeW, badgeTop, badgeRight, badgeBot);
            drawCompactAlertBadge(c, alertRect, tr, trMgr.getAlertIconBitmapCopy());
            clusterLeft = alertRect.left;
        }

        // Optional compact 70mai A500S distance badge neatly to the left of the cluster
        if (showAdas) {
            float adW = limitRad * 1.18f;
            float adRight = clusterLeft - Math.max(8f, limitRad * 0.12f);
            RectF adRect = new RectF(adRight - adW, badgeTop, adRight, badgeBot);
            drawCompactAdasBadge(c, adRect, ad);
        }

        // Draw speed limit circle (red border) & bottom-left current speed circle (dashed blue border)
        if (hasLimit) {
            drawSpeedLimitCircle(c, limitCx, limitCy, limitRad, tr.speedLimitKmh);
            drawCurrentSpeedCircle(c, spdCx, spdCy, spdRad, speedVal, tr.overspeed);
        } else {
            drawCurrentSpeedCircle(c, limitCx - limitRad * 0.14f, limitCy + limitRad * 0.06f, limitRad * 0.80f, speedVal, tr.overspeed);
        }
    }

    /**
     * Renders 1:1 square & 2:1 band HUD artwork by compositing Google-Maps-style circles onto
     * the playing track's original album cover (or full-cover speed limit sign when minimized).
     */
    public static byte[][] renderStandaloneCardJpegs(Context ctx, int sizePx, boolean fullLimitCover) {
        int sqSize = Math.max(512, Math.min(800, sizePx));
        int bandW = sqSize;
        int bandH = sqSize / 2;

        Bitmap origCover = fullLimitCover ? null : AutoBridge.get().getOriginalCoverBitmapCopy();
        try {
            Bitmap sqBmp = buildCoverCanvas(origCover, sqSize, sqSize, fullLimitCover);
            drawOverlayOnBitmap(ctx, sqBmp, fullLimitCover);
            byte[] sqBytes = toJpeg(sqBmp, 93);
            sqBmp.recycle();

            Bitmap bandBmp = buildCoverCanvas(origCover, bandW, bandH, fullLimitCover);
            drawOverlayOnBitmap(ctx, bandBmp, fullLimitCover);
            byte[] bandBytes = toJpeg(bandBmp, 91);
            bandBmp.recycle();

            return new byte[][]{sqBytes, bandBytes};
        } finally {
            if (origCover != null && !origCover.isRecycled()) {
                origCover.recycle();
            }
        }
    }

    private static Bitmap buildCoverCanvas(Bitmap orig, int outW, int outH, boolean fullLimitCover) {
        Bitmap dst = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(dst);
        if (!fullLimitCover && orig != null && !orig.isRecycled() && orig.getWidth() > 0 && orig.getHeight() > 0) {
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
                    Color.rgb(20, 25, 38), Color.rgb(10, 12, 18),
                    Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, outW, outH, bg);
        }
        return dst;
    }

    private static void drawFullSpeedLimitCover(
            Bitmap bmp,
            TrafficShareManager.TrafficSnapshot tr,
            AdasA500sManager.AdasSnapshot ad
    ) {
        Canvas c = new Canvas(bmp);
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int bgColor = tr.overspeed ? Color.rgb(72, 10, 14) : Color.rgb(12, 16, 24);
        c.drawColor(bgColor);

        float rad = Math.min(w, h) * 0.47f;
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        if (tr.speedLimitKmh > 0) {
            drawSpeedLimitCircle(c, cx, cy, rad, tr.speedLimitKmh);
        } else {
            int speedVal = tr.speedKmh >= 0 ? tr.speedKmh : ad.speedKmh;
            drawCurrentSpeedCircle(c, cx, cy, rad, speedVal, tr.overspeed);
        }
    }

    private static void drawSpeedLimitCircle(Canvas c, float cx, float cy, float rad, int limit) {
        Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadow.setColor(Color.argb(95, 0, 0, 0));
        c.drawCircle(cx, cy + rad * 0.05f, rad * 1.03f, shadow);

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.WHITE);
        c.drawCircle(cx, cy, rad, fill);

        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(5f, rad * 0.21f));
        ring.setColor(Color.rgb(225, 30, 30));
        c.drawCircle(cx, cy, rad * 0.875f, ring);

        Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
        num.setColor(Color.BLACK);
        num.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        num.setTextAlign(Paint.Align.CENTER);
        num.setTextSize(limit >= 100 ? rad * 0.78f : rad * 0.96f);
        Paint.FontMetrics fm = num.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(String.valueOf(limit), cx, baseline, num);
    }

    private static void drawCurrentSpeedCircle(Canvas c, float cx, float cy, float rad, int speedKmh, boolean overspeed) {
        Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadow.setColor(Color.argb(115, 0, 0, 0));
        c.drawCircle(cx, cy + rad * 0.06f, rad * 1.06f, shadow);

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(overspeed ? Color.rgb(255, 232, 232) : Color.argb(248, 244, 247, 252));
        c.drawCircle(cx, cy, rad, fill);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Math.max(2.5f, rad * 0.11f));
        border.setColor(overspeed ? Color.rgb(225, 30, 30) : Color.rgb(42, 132, 224));
        float dashLen = Math.max(4f, rad * 0.26f);
        border.setPathEffect(new DashPathEffect(new float[]{dashLen, dashLen * 0.7f}, 0f));
        c.drawCircle(cx, cy, rad * 0.88f, border);

        String txt = speedKmh >= 0 ? String.valueOf(speedKmh) : "--";
        Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
        num.setColor(overspeed ? Color.rgb(215, 24, 24) : Color.rgb(22, 26, 36));
        num.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        num.setTextAlign(Paint.Align.CENTER);
        float maxW = rad * 1.48f;
        float sz = fitTextSize(num, txt, maxW, txt.length() >= 3 ? rad * 0.80f : rad * 0.96f, rad * 0.50f);
        num.setTextSize(sz);
        Paint.FontMetrics fm = num.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(txt, cx, baseline, num);
    }

    private static void drawCompactAlertBadge(
            Canvas c,
            RectF rect,
            TrafficShareManager.TrafficSnapshot tr,
            Bitmap alertIcon
    ) {
        drawBadgeShell(c, rect, Color.argb(200, 255, 204, 0), 2.2f, Color.argb(220, 14, 18, 28));

        float pad = Math.max(5f, rect.width() * 0.10f);
        float iconAreaH = rect.height() * 0.54f;
        float iconSz = Math.min(rect.width() - pad * 2f, iconAreaH);
        float ix = rect.centerX() - iconSz / 2f;
        float iy = rect.top + Math.max(4f, (rect.height() * 0.58f - iconSz) / 2f);

        if (alertIcon != null && !alertIcon.isRecycled()) {
            c.drawBitmap(alertIcon, null, new RectF(ix, iy, ix + iconSz, iy + iconSz), null);
        } else {
            drawFallbackWarningTriangle(c, rect.centerX(), iy + iconSz / 2f, iconSz * 0.44f);
        }

        String distStr = (tr.alertDistanceM >= 0 && tr.alertDistanceM <= 5000)
                ? (tr.alertDistanceM + "m")
                : (tr.alertValue > 0 ? String.valueOf(tr.alertValue) : "!");
        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        txt.setTextAlign(Paint.Align.CENTER);
        txt.setColor(Color.WHITE);
        float maxW = Math.max(16f, rect.width() - pad * 1.4f);
        float sz = fitTextSize(txt, distStr, maxW, rect.height() * 0.25f, rect.height() * 0.16f);
        txt.setTextSize(sz);
        c.drawText(distStr, rect.centerX(), rect.bottom - rect.height() * 0.13f, txt);
    }

    private static void drawFallbackWarningTriangle(Canvas c, float cx, float cy, float r) {
        Path tri = new Path();
        tri.moveTo(cx, cy - r);
        tri.lineTo(cx + r * 0.95f, cy + r * 0.8f);
        tri.lineTo(cx - r * 0.95f, cy + r * 0.8f);
        tri.close();

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.rgb(255, 204, 0));
        c.drawPath(tri, fill);

        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(2.2f, r * 0.16f));
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(Color.rgb(215, 32, 32));
        c.drawPath(tri, stroke);

        Paint bang = new Paint(Paint.ANTI_ALIAS_FLAG);
        bang.setColor(Color.BLACK);
        bang.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        bang.setTextAlign(Paint.Align.CENTER);
        bang.setTextSize(r * 1.05f);
        c.drawText("!", cx, cy + r * 0.56f, bang);
    }

    private static void drawCompactAdasBadge(Canvas c, RectF rect, AdasA500sManager.AdasSnapshot ad) {
        int col = adasLevelColor(ad.level);
        int bgCol = ad.level == AdasA500sManager.LEVEL_TOO_CLOSE
                ? Color.argb(235, 95, 14, 18)
                : Color.argb(220, 14, 18, 28);
        drawBadgeShell(c, rect, col, ad.level == AdasA500sManager.LEVEL_TOO_CLOSE ? 3.0f : 2.2f, bgCol);

        float pad = Math.max(5f, rect.width() * 0.10f);
        float maxW = Math.max(16f, rect.width() - pad * 1.4f);

        Paint mainTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        mainTxt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        mainTxt.setTextAlign(Paint.Align.CENTER);
        mainTxt.setColor(ad.distanceM > 0 ? col : Color.rgb(180, 190, 205));
        String distStr = ad.distanceM > 0 ? (ad.distanceM + "m") : "--m";
        mainTxt.setTextSize(fitTextSize(mainTxt, distStr, maxW, rect.height() * 0.30f, rect.height() * 0.17f));
        c.drawText(distStr, rect.centerX(), rect.top + rect.height() * 0.44f, mainTxt);

        Paint subTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        subTxt.setTextAlign(Paint.Align.CENTER);
        subTxt.setColor(Color.rgb(215, 222, 232));
        String minStr = ad.minimumM > 0 ? (">" + ad.minimumM + "m") : "A500S";
        subTxt.setTextSize(fitTextSize(subTxt, minStr, maxW, rect.height() * 0.20f, rect.height() * 0.14f));
        c.drawText(minStr, rect.centerX(), rect.top + rect.height() * 0.72f, subTxt);

        drawRulerBar(c, rect.left + pad, rect.bottom - rect.height() * 0.14f, rect.width() - pad * 2f, 4f, ad, col);
    }

    private static void drawBadgeShell(Canvas c, RectF rect, int borderCol, float strokeW, int bgCol) {
        float r = Math.min(18f, rect.width() * 0.24f);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(bgCol);
        c.drawRoundRect(rect, r, r, bg);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(strokeW);
        border.setColor(borderCol);
        c.drawRoundRect(rect, r, r, border);
    }

    private static void drawRulerBar(Canvas c, float x, float y, float width, float barH, AdasA500sManager.AdasSnapshot ad, int col) {
        if (width <= 14f) return;
        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setColor(Color.argb(90, 255, 255, 255));
        c.drawRoundRect(new RectF(x, y, x + width, y + barH), barH / 2f, barH / 2f, track);

        if (ad.minimumM > 0) {
            Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
            tick.setColor(Color.WHITE);
            float midX = x + width * 0.5f;
            c.drawRect(midX - 1.5f, y - 2.5f, midX + 1.5f, y + barH + 2.5f, tick);
        }
        int maxRef = ad.minimumM > 0 ? ad.minimumM * 2 : 120;
        if (ad.distanceM > 0) {
            float frac = Math.max(0.05f, Math.min(1.0f, ad.distanceM / (float) maxRef));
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

    private static byte[] toJpeg(Bitmap bmp, int quality) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
        return bos.toByteArray();
    }
}
