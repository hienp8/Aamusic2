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
     * Renders standalone dark HUD card (512..640px) from Waze/Wyn + 70mai A500S telemetry
     * without requiring any external app screen capture.
     */
    public static byte[][] renderStandaloneCardJpegs(Context ctx, int sizePx) {
        int sqSize = Math.max(512, Math.min(800, sizePx));
        int bandW = sqSize;
        int bandH = sqSize / 2;

        TrafficShareManager trMgr = TrafficShareManager.get(ctx);
        TrafficShareManager.TrafficSnapshot tr = trMgr.getSnapshotCopy();
        Bitmap alertIcon = trMgr.getAlertIconBitmapCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(ctx).getSnapshotCopy();

        Bitmap sqBmp = Bitmap.createBitmap(sqSize, sqSize, Bitmap.Config.ARGB_8888);
        drawStandaloneSquare(new Canvas(sqBmp), sqSize, sqSize, tr, alertIcon, ad);
        byte[] sqBytes = toJpeg(sqBmp, 93);
        sqBmp.recycle();

        Bitmap bandBmp = Bitmap.createBitmap(bandW, bandH, Bitmap.Config.ARGB_8888);
        drawStandaloneBand(new Canvas(bandBmp), bandW, bandH, tr, alertIcon, ad);
        byte[] bandBytes = toJpeg(bandBmp, 91);
        bandBmp.recycle();

        return new byte[][]{sqBytes, bandBytes};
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

    private static void drawStandaloneSquare(
            Canvas c,
            int w,
            int h,
            TrafficShareManager.TrafficSnapshot tr,
            Bitmap alertIcon,
            AdasA500sManager.AdasSnapshot ad
    ) {
        c.drawColor(Color.rgb(12, 16, 24));

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Header source label
        p.setColor(Color.rgb(142, 152, 170));
        p.setTextSize(w * 0.036f);
        String header = (tr.connected && !tr.sourceLabel.isEmpty()) ? tr.sourceLabel.toUpperCase(Locale.US) : "AMUSIC HUD";
        if (ad.enabled) header += "  •  70MAI A500S";
        c.drawText(header, w * 0.06f, h * 0.08f, p);

        // Current speed big left
        int speed = tr.speedKmh >= 0 ? tr.speedKmh : (ad.speedKmh >= 0 ? ad.speedKmh : 0);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextSize(w * 0.25f);
        p.setColor(tr.overspeed ? Color.rgb(255, 69, 58) : Color.WHITE);
        c.drawText(String.valueOf(speed), w * 0.06f, h * 0.34f, p);

        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(w * 0.048f);
        p.setColor(Color.rgb(150, 160, 178));
        c.drawText("km/h", w * 0.07f, h * 0.41f, p);

        // Speed limit circle top-right
        if (tr.speedLimitKmh > 0) {
            drawSpeedLimitCircle(c, w * 0.78f, h * 0.26f, w * 0.135f, tr.speedLimitKmh);
        }

        // Middle alert row (camera / road sign)
        float midTop = h * 0.46f;
        if (tr.alertType > 0 || (tr.alertLabel != null && !tr.alertLabel.isEmpty())) {
            RectF card = new RectF(w * 0.05f, midTop, w * 0.95f, midTop + h * 0.16f);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(Color.rgb(23, 29, 42));
            c.drawRoundRect(card, 20f, 20f, bg);
            float tx = card.left + 20f;
            if (alertIcon != null && !alertIcon.isRecycled()) {
                float sz = card.height() * 0.72f;
                c.drawBitmap(alertIcon, null, new RectF(tx, card.centerY() - sz / 2f, tx + sz, card.centerY() + sz / 2f), null);
                tx += sz + 18f;
            }
            p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            p.setColor(Color.rgb(255, 204, 0));
            p.setTextSize(w * 0.055f);
            String dStr = tr.alertDistanceM >= 0 ? (tr.alertDistanceM + " m  •  ") : "";
            c.drawText(trimToWidth(dStr + tr.alertLabel, card.right - tx - 14f, p), tx, card.centerY() + w * 0.02f, p);
        }

        // Bottom ADAS card
        if (ad.enabled) {
            RectF adRect = new RectF(w * 0.05f, h * 0.65f, w * 0.95f, h * 0.95f);
            drawAdasPill(c, adRect, ad);
        }
    }

    private static void drawStandaloneBand(
            Canvas c,
            int w,
            int h,
            TrafficShareManager.TrafficSnapshot tr,
            Bitmap alertIcon,
            AdasA500sManager.AdasSnapshot ad
    ) {
        c.drawColor(Color.rgb(12, 16, 24));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        int speed = tr.speedKmh >= 0 ? tr.speedKmh : (ad.speedKmh >= 0 ? ad.speedKmh : 0);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextSize(h * 0.44f);
        p.setColor(tr.overspeed ? Color.rgb(255, 69, 58) : Color.WHITE);
        c.drawText(String.valueOf(speed), w * 0.04f, h * 0.56f, p);

        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(h * 0.11f);
        p.setColor(Color.rgb(155, 165, 182));
        c.drawText("km/h", w * 0.045f, h * 0.76f, p);

        if (tr.speedLimitKmh > 0) {
            drawSpeedLimitCircle(c, w * 0.36f, h * 0.46f, h * 0.25f, tr.speedLimitKmh);
        } else if (alertIcon != null && !alertIcon.isRecycled()) {
            float sz = h * 0.48f;
            c.drawBitmap(alertIcon, null, new RectF(w * 0.28f, h * 0.22f, w * 0.28f + sz, h * 0.22f + sz), null);
        }

        if (ad.enabled) {
            RectF adRect = new RectF(w * 0.50f, h * 0.14f, w * 0.96f, h * 0.86f);
            drawAdasPill(c, adRect, ad);
        } else if (tr.alertLabel != null && !tr.alertLabel.isEmpty()) {
            p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            p.setColor(Color.rgb(255, 204, 0));
            p.setTextSize(h * 0.15f);
            String dStr = tr.alertDistanceM >= 0 ? (tr.alertDistanceM + "m ") : "";
            c.drawText(trimToWidth(dStr + tr.alertLabel, w * 0.46f, p), w * 0.50f, h * 0.56f, p);
        }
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
