package com.hud.amusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

/**
 * Renders live Morphee Waze/Wyn traffic alerts and 70mai A500S ADAS distance gauges
 * either as compact HUD overlays on captured speed-app bitmaps or as standalone Android Auto
 * artwork cards (1:1 square & 2:1 band).
 */
public final class HudOverlayRenderer {

    private HudOverlayRenderer() {
    }

    public static boolean hasLiveTelemetry(Context ctx) {
        long now = System.currentTimeMillis();
        TrafficShareManager.TrafficSnapshot tr = TrafficShareManager.get(ctx).getSnapshotCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(ctx).getSnapshotCopy();
        boolean trLive = tr.connected && tr.updatedAtMs > 0L && (now - tr.updatedAtMs) < 12000L;
        boolean adLive = ad.enabled && (ad.streaming || ad.distanceM > 0);
        return trLive || adLive;
    }

    /**
     * Draws compact traffic-limit and ADAS distance pills on top of an existing cropped HUD bitmap.
     */
    public static void drawOverlayOnBitmap(Context ctx, Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        long now = System.currentTimeMillis();
        TrafficShareManager trMgr = TrafficShareManager.get(ctx);
        TrafficShareManager.TrafficSnapshot tr = trMgr.getSnapshotCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(ctx).getSnapshotCopy();

        boolean showTraffic = tr.connected && tr.updatedAtMs > 0L && (now - tr.updatedAtMs) < 12000L
                && (tr.speedLimitKmh > 0 || tr.alertDistanceM >= 0 || tr.speedKmh >= 0);
        boolean showAdas = ad.enabled && (ad.streaming || ad.distanceM > 0);
        if (!showTraffic && !showAdas) return;

        Canvas c = new Canvas(bmp);
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        boolean compactBand = h < w * 0.7f;
        float pad = Math.max(10f, w * 0.025f);
        float cardH = compactBand ? Math.max(54f, h * 0.28f) : Math.max(66f, h * 0.17f);

        if (showTraffic) {
            float pillW = showAdas ? (w * 0.44f) : (w * 0.52f);
            RectF rect = new RectF(pad, h - pad - cardH, pad + pillW, h - pad);
            drawTrafficPill(c, rect, tr, trMgr.getAlertIconBitmapCopy());
        }

        if (showAdas) {
            float pillW = showTraffic ? (w * 0.46f) : (w * 0.56f);
            RectF rect = new RectF(w - pad - pillW, h - pad - cardH, w - pad, h - pad);
            drawAdasPill(c, rect, ad);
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
            drawBottomScrim(sqBmp, 0.34f);
            drawOverlayOnBitmap(ctx, sqBmp);
            byte[] sqBytes = toJpeg(sqBmp, 93);
            sqBmp.recycle();

            Bitmap bandBmp = buildCoverCanvas(origCover, bandW, bandH);
            drawBottomScrim(bandBmp, 0.45f);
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
            bg.setShader(new android.graphics.LinearGradient(
                    0f, 0f, outW, outH,
                    Color.rgb(22, 27, 42), Color.rgb(10, 12, 18),
                    android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, outW, outH, bg);
        }
        return dst;
    }

    private static void drawBottomScrim(Bitmap bmp, float heightFrac) {
        Canvas c = new Canvas(bmp);
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        float topY = h * (1f - Math.max(0.15f, Math.min(0.65f, heightFrac)));
        Paint p = new Paint();
        p.setShader(new android.graphics.LinearGradient(
                0f, topY, 0f, h,
                Color.TRANSPARENT, Color.argb(175, 8, 10, 16),
                android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0f, topY, w, h, p);
    }

    private static void drawTrafficPill(
            Canvas c,
            RectF rect,
            TrafficShareManager.TrafficSnapshot tr,
            Bitmap alertIcon
    ) {
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.argb(215, 13, 17, 25));
        float r = Math.min(18f, rect.height() * 0.25f);
        c.drawRoundRect(rect, r, r, bg);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2.5f);
        border.setColor(tr.overspeed ? Color.rgb(255, 69, 58) : Color.argb(140, 255, 255, 255));
        c.drawRoundRect(rect, r, r, border);

        float x = rect.left + rect.height() * 0.15f;
        float cy = rect.centerY();

        if (tr.speedLimitKmh > 0) {
            float rad = rect.height() * 0.36f;
            drawSpeedLimitCircle(c, x + rad, cy, rad, tr.speedLimitKmh);
            x += rad * 2f + rect.height() * 0.14f;
        }

        if (alertIcon != null && !alertIcon.isRecycled()) {
            float sz = rect.height() * 0.66f;
            RectF dst = new RectF(x, cy - sz / 2f, x + sz, cy + sz / 2f);
            c.drawBitmap(alertIcon, null, dst, null);
            x += sz + rect.height() * 0.12f;
        }

        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        txt.setColor(tr.overspeed ? Color.rgb(255, 85, 75) : Color.WHITE);
        txt.setTextSize(rect.height() * 0.34f);

        String primary;
        if (tr.alertDistanceM >= 0 && tr.alertDistanceM <= 1200) {
            primary = tr.alertDistanceM + "m";
        } else if (tr.speedKmh >= 0) {
            primary = tr.speedKmh + " km/h";
        } else {
            primary = tr.sourceLabel.isEmpty() ? "Traffic" : tr.sourceLabel;
        }
        c.drawText(primary, x, cy + rect.height() * 0.04f, txt);

        if (tr.alertLabel != null && !tr.alertLabel.isEmpty() && x < rect.right - 24f) {
            Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG);
            sub.setColor(Color.rgb(255, 195, 77));
            sub.setTextSize(rect.height() * 0.22f);
            c.drawText(trimToWidth(tr.alertLabel, rect.right - x - 8f, sub), x, cy + rect.height() * 0.31f, sub);
        }
    }

    private static void drawAdasPill(Canvas c, RectF rect, AdasA500sManager.AdasSnapshot ad) {
        int col = adasLevelColor(ad.level);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(ad.level == AdasA500sManager.LEVEL_TOO_CLOSE
                ? Color.argb(235, 95, 14, 18)
                : Color.argb(215, 13, 17, 25));
        float r = Math.min(18f, rect.height() * 0.25f);
        c.drawRoundRect(rect, r, r, bg);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(ad.level == AdasA500sManager.LEVEL_TOO_CLOSE ? 3.5f : 2.5f);
        border.setColor(col);
        c.drawRoundRect(rect, r, r, border);

        float pad = rect.height() * 0.14f;
        Paint mainTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        mainTxt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        mainTxt.setColor(ad.distanceM > 0 ? col : Color.rgb(160, 170, 185));
        mainTxt.setTextSize(rect.height() * 0.42f);

        String distStr = ad.distanceM > 0 ? (ad.distanceM + "m") : "--m";
        c.drawText(distStr, rect.left + pad, rect.top + rect.height() * 0.48f, mainTxt);

        Paint subTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        subTxt.setColor(Color.rgb(215, 222, 232));
        subTxt.setTextSize(rect.height() * 0.22f);
        String minStr = ad.minimumM > 0
                ? ("Min " + ad.minimumM + "m" + (ad.level == AdasA500sManager.LEVEL_TOO_CLOSE ? " !" : ""))
                : (ad.streaming ? "A500S OK" : "Chờ A500S");
        c.drawText(minStr, rect.left + pad, rect.top + rect.height() * 0.74f, subTxt);

        // Mini ruler gauge at bottom of pill
        drawRulerBar(c, rect.left + pad, rect.bottom - rect.height() * 0.16f, rect.width() - pad * 2f, 5f, ad, col);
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
