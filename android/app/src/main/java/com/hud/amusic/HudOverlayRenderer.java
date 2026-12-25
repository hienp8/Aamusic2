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
        // On 1:1 (640x640): x = 79.5% + 12.6% = 92.1% keeps right edge cleanly inside Coolwalk card corner.
        // On 2:1 (640x320): y = 4%..58.9% stays cleanly in top-right without colliding with title/controls.
        float limitRad = compactBand ? h * 0.240f : w * 0.126f;
        float limitCx = compactBand ? w * 0.812f : w * 0.795f;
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
            drawTypedAlertIcon(c, new RectF(ix, iy, ix + iconSz, iy + iconSz), tr.alertType, tr.alertValue);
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

    private static void drawTypedAlertIcon(Canvas c, RectF box, int type, int value) {
        float cx = box.centerX();
        float cy = box.centerY();
        float s = Math.min(box.width(), box.height());

        if (type == 3 || type == 75 || type == 61) {
            drawTrafficLightIcon(c, cx, cy, s, type == 3, type == 61);
            return;
        }
        if (type == 2 || (type >= 40 && type <= 46)) {
            drawSpeedCameraIcon(c, cx, cy, s);
            return;
        }
        if (type == 1) {
            drawPoliceIcon(c, cx, cy, s);
            return;
        }
        if (type == 5) {
            drawAccidentIcon(c, cx, cy, s);
            return;
        }
        if (type == 6) {
            drawTrafficJamIcon(c, cx, cy, s);
            return;
        }
        if (type == 7 || type == 17) {
            drawNoEntryIcon(c, cx, cy, s);
            return;
        }
        if (type == 8 && value > 0) {
            drawSpeedLimitCircle(c, cx, cy, s * 0.46f, value);
            return;
        }
        if (type == 9 || type == 10 || type == 22 || type == 25) {
            drawProhibitionCircleIcon(c, cx, cy, s, type);
            return;
        }
        if (type == 11) {
            drawRailroadIcon(c, cx, cy, s);
            return;
        }
        if (type == 12) {
            drawTollBoothIcon(c, cx, cy, s);
            return;
        }
        if (type == 14) {
            drawConstructionIcon(c, cx, cy, s);
            return;
        }
        if (type == 15 || type == 56) {
            drawRoadSurfaceIcon(c, cx, cy, s, type == 56);
            return;
        }
        if (type == 23 || type == 24) {
            drawResidentialIcon(c, cx, cy, s, type == 24);
            return;
        }
        if (type == 57) {
            drawSchoolZoneIcon(c, cx, cy, s);
            return;
        }
        if (type == 16 || (type >= 50 && type <= 55)) {
            drawWeatherWarningIcon(c, cx, cy, s);
            return;
        }
        if (type == 26 || type == 27 || type == 72 || type == 73 || type == 74) {
            drawRedProhibitRingWithGlyph(c, cx, cy, s, type == 27 || type == 74 ? "M" : "C");
            return;
        }
        if (type >= 28 && type <= 36) {
            drawTurnOrStopProhibitIcon(c, cx, cy, s, type);
            return;
        }
        if (type == 58 || type == 76 || type == 77 || type == 78 || type == 79) {
            drawLaneOrBridgeWarningIcon(c, cx, cy, s);
            return;
        }
        drawFallbackWarningTriangle(c, cx, cy, s * 0.44f);
    }

    private static void drawTrafficLightIcon(Canvas c, float cx, float cy, float s, boolean withCam, boolean broken) {
        float hw = s * 0.25f;
        float hh = s * 0.46f;
        RectF body = new RectF(cx - hw, cy - hh, cx + hw, cy + hh);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.rgb(34, 38, 48));
        c.drawRoundRect(body, s * 0.12f, s * 0.12f, bg);

        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1.8f, s * 0.055f));
        rim.setColor(broken ? Color.rgb(255, 204, 0) : Color.rgb(198, 205, 218));
        c.drawRoundRect(body, s * 0.12f, s * 0.12f, rim);

        float r = s * 0.105f;
        Paint lamp = new Paint(Paint.ANTI_ALIAS_FLAG);
        lamp.setColor(Color.rgb(255, 59, 48));
        c.drawCircle(cx, cy - hh * 0.56f, r, lamp);
        lamp.setColor(Color.rgb(255, 204, 0));
        c.drawCircle(cx, cy, r, lamp);
        lamp.setColor(broken ? Color.rgb(95, 100, 110) : Color.rgb(52, 199, 89));
        c.drawCircle(cx, cy + hh * 0.56f, r, lamp);

        if (withCam) {
            float lx = cx + hw * 0.92f;
            float ly = cy - hh * 0.60f;
            Paint lensRim = new Paint(Paint.ANTI_ALIAS_FLAG);
            lensRim.setColor(Color.rgb(20, 26, 36));
            c.drawCircle(lx, ly, s * 0.16f, lensRim);
            Paint lens = new Paint(Paint.ANTI_ALIAS_FLAG);
            lens.setColor(Color.rgb(56, 172, 255));
            c.drawCircle(lx, ly, s * 0.105f, lens);
        }
    }

    private static void drawSpeedCameraIcon(Canvas c, float cx, float cy, float s) {
        Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
        circle.setColor(Color.rgb(245, 248, 252));
        c.drawCircle(cx, cy, s * 0.46f, circle);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2.2f, s * 0.085f));
        ring.setColor(Color.rgb(32, 132, 232));
        c.drawCircle(cx, cy, s * 0.42f, ring);

        Paint cam = new Paint(Paint.ANTI_ALIAS_FLAG);
        cam.setColor(Color.rgb(28, 32, 42));
        c.drawRoundRect(new RectF(cx - s * 0.25f, cy - s * 0.12f, cx + s * 0.15f, cy + s * 0.17f), s * 0.05f, s * 0.05f, cam);
        // Camera hood / top
        c.drawRoundRect(new RectF(cx - s * 0.18f, cy - s * 0.22f, cx + s * 0.08f, cy - s * 0.09f), s * 0.04f, s * 0.04f, cam);
        // Lens barrel to right
        Path hood = new Path();
        hood.moveTo(cx + s * 0.12f, cy - s * 0.08f);
        hood.lineTo(cx + s * 0.27f, cy - s * 0.15f);
        hood.lineTo(cx + s * 0.27f, cy + s * 0.15f);
        hood.lineTo(cx + s * 0.12f, cy + s * 0.09f);
        hood.close();
        c.drawPath(hood, cam);

        Paint lens = new Paint(Paint.ANTI_ALIAS_FLAG);
        lens.setColor(Color.rgb(56, 178, 255));
        c.drawCircle(cx - s * 0.05f, cy + s * 0.025f, s * 0.095f, lens);
        Paint flash = new Paint(Paint.ANTI_ALIAS_FLAG);
        flash.setColor(Color.rgb(235, 45, 45));
        c.drawCircle(cx - s * 0.17f, cy - s * 0.16f, s * 0.045f, flash);
    }

    private static void drawPoliceIcon(Canvas c, float cx, float cy, float s) {
        Paint shield = new Paint(Paint.ANTI_ALIAS_FLAG);
        shield.setColor(Color.rgb(26, 98, 214));
        Path p = new Path();
        p.moveTo(cx, cy - s * 0.44f);
        p.lineTo(cx + s * 0.36f, cy - s * 0.28f);
        p.lineTo(cx + s * 0.30f, cy + s * 0.16f);
        p.lineTo(cx, cy + s * 0.45f);
        p.lineTo(cx - s * 0.30f, cy + s * 0.16f);
        p.lineTo(cx - s * 0.36f, cy - s * 0.28f);
        p.close();
        c.drawPath(p, shield);

        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(2f, s * 0.06f));
        rim.setColor(Color.WHITE);
        c.drawPath(p, rim);

        // Red + Blue police beacon bars on top half
        Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
        light.setColor(Color.rgb(255, 59, 48));
        c.drawRoundRect(new RectF(cx - s * 0.21f, cy - s * 0.16f, cx - s * 0.02f, cy + s * 0.02f), s * 0.04f, s * 0.04f, light);
        light.setColor(Color.rgb(70, 195, 255));
        c.drawRoundRect(new RectF(cx + s * 0.02f, cy - s * 0.16f, cx + s * 0.21f, cy + s * 0.02f), s * 0.04f, s * 0.04f, light);

        Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);
        star.setColor(Color.rgb(255, 214, 10));
        c.drawCircle(cx, cy + s * 0.17f, s * 0.09f, star);
    }

    private static void drawAccidentIcon(Canvas c, float cx, float cy, float s) {
        drawFallbackWarningTriangle(c, cx, cy, s * 0.44f);
        // Red crash starburst accent at top center
        Paint burst = new Paint(Paint.ANTI_ALIAS_FLAG);
        burst.setColor(Color.rgb(225, 32, 32));
        c.drawCircle(cx, cy - s * 0.02f, s * 0.12f, burst);
    }

    private static void drawTrafficJamIcon(Canvas c, float cx, float cy, float s) {
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.rgb(255, 240, 224));
        c.drawCircle(cx, cy, s * 0.46f, bg);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2.2f, s * 0.08f));
        ring.setColor(Color.rgb(235, 54, 42));
        c.drawCircle(cx, cy, s * 0.42f, ring);

        Paint car = new Paint(Paint.ANTI_ALIAS_FLAG);
        car.setColor(Color.rgb(42, 46, 56));
        c.drawRoundRect(new RectF(cx - s * 0.24f, cy - s * 0.21f, cx + s * 0.08f, cy - s * 0.04f), s * 0.05f, s * 0.05f, car);
        c.drawRoundRect(new RectF(cx - s * 0.08f, cy + s * 0.03f, cx + s * 0.24f, cy + s * 0.21f), s * 0.05f, s * 0.05f, car);

        Paint brake = new Paint(Paint.ANTI_ALIAS_FLAG);
        brake.setColor(Color.rgb(255, 45, 45));
        c.drawCircle(cx - s * 0.17f, cy - s * 0.12f, s * 0.04f, brake);
        c.drawCircle(cx + s * 0.17f, cy + s * 0.12f, s * 0.04f, brake);
    }

    private static void drawNoEntryIcon(Canvas c, float cx, float cy, float s) {
        Paint red = new Paint(Paint.ANTI_ALIAS_FLAG);
        red.setColor(Color.rgb(220, 32, 32));
        c.drawCircle(cx, cy, s * 0.44f, red);
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(Color.WHITE);
        c.drawRoundRect(new RectF(cx - s * 0.28f, cy - s * 0.085f, cx + s * 0.28f, cy + s * 0.085f), s * 0.03f, s * 0.03f, bar);
    }

    private static void drawProhibitionCircleIcon(Canvas c, float cx, float cy, float s, int type) {
        boolean isEnd = (type == 10 || type == 22 || type == 25);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.WHITE);
        c.drawCircle(cx, cy, s * 0.44f, bg);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2.2f, s * 0.095f));
        ring.setColor(isEnd ? Color.rgb(90, 96, 108) : Color.rgb(225, 30, 30));
        c.drawCircle(cx, cy, s * 0.39f, ring);

        if (type == 9 || type == 10) {
            Paint leftCar = new Paint(Paint.ANTI_ALIAS_FLAG);
            leftCar.setColor(isEnd ? Color.rgb(100, 106, 118) : Color.rgb(225, 30, 30));
            c.drawRoundRect(new RectF(cx - s * 0.24f, cy - s * 0.11f, cx - s * 0.03f, cy + s * 0.12f), s * 0.04f, s * 0.04f, leftCar);
            Paint rightCar = new Paint(Paint.ANTI_ALIAS_FLAG);
            rightCar.setColor(isEnd ? Color.rgb(100, 106, 118) : Color.rgb(34, 38, 46));
            c.drawRoundRect(new RectF(cx + s * 0.03f, cy - s * 0.11f, cx + s * 0.24f, cy + s * 0.12f), s * 0.04f, s * 0.04f, rightCar);
        }
        if (isEnd) {
            Paint slash = new Paint(Paint.ANTI_ALIAS_FLAG);
            slash.setColor(Color.rgb(60, 65, 76));
            slash.setStrokeWidth(Math.max(2.2f, s * 0.09f));
            c.drawLine(cx - s * 0.26f, cy + s * 0.26f, cx + s * 0.26f, cy - s * 0.26f, slash);
        }
    }

    private static void drawRailroadIcon(Canvas c, float cx, float cy, float s) {
        drawEmptyWarningTriangle(c, cx, cy, s * 0.45f, Color.WHITE);
        Paint x = new Paint(Paint.ANTI_ALIAS_FLAG);
        x.setColor(Color.rgb(30, 34, 42));
        x.setStrokeWidth(Math.max(2f, s * 0.07f));
        c.drawLine(cx - s * 0.13f, cy - s * 0.04f, cx + s * 0.13f, cy + s * 0.22f, x);
        c.drawLine(cx + s * 0.13f, cy - s * 0.04f, cx - s * 0.13f, cy + s * 0.22f, x);
    }

    private static void drawTollBoothIcon(Canvas c, float cx, float cy, float s) {
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.rgb(30, 112, 224));
        c.drawRoundRect(new RectF(cx - s * 0.40f, cy - s * 0.40f, cx + s * 0.40f, cy + s * 0.40f), s * 0.10f, s * 0.10f, bg);
        Paint barrier = new Paint(Paint.ANTI_ALIAS_FLAG);
        barrier.setColor(Color.WHITE);
        c.drawRoundRect(new RectF(cx - s * 0.28f, cy + s * 0.02f, cx + s * 0.28f, cy + s * 0.14f), s * 0.03f, s * 0.03f, barrier);
        Paint coin = new Paint(Paint.ANTI_ALIAS_FLAG);
        coin.setColor(Color.rgb(255, 212, 26));
        c.drawCircle(cx, cy - s * 0.14f, s * 0.11f, coin);
    }

    private static void drawConstructionIcon(Canvas c, float cx, float cy, float s) {
        drawEmptyWarningTriangle(c, cx, cy, s * 0.45f, Color.rgb(255, 214, 10));
        Paint cone = new Paint(Paint.ANTI_ALIAS_FLAG);
        cone.setColor(Color.rgb(235, 92, 16));
        Path p = new Path();
        p.moveTo(cx, cy - s * 0.12f);
        p.lineTo(cx + s * 0.14f, cy + s * 0.24f);
        p.lineTo(cx - s * 0.14f, cy + s * 0.24f);
        p.close();
        c.drawPath(p, cone);
    }

    private static void drawRoadSurfaceIcon(Canvas c, float cx, float cy, float s, boolean bump) {
        drawEmptyWarningTriangle(c, cx, cy, s * 0.45f, Color.WHITE);
        Paint road = new Paint(Paint.ANTI_ALIAS_FLAG);
        road.setColor(Color.rgb(24, 28, 36));
        road.setStyle(Paint.Style.STROKE);
        road.setStrokeWidth(Math.max(2f, s * 0.075f));
        Path p = new Path();
        p.moveTo(cx - s * 0.20f, cy + s * 0.18f);
        p.lineTo(cx - s * 0.09f, cy + s * 0.18f);
        p.quadTo(cx, bump ? cy - s * 0.02f : cy + s * 0.30f, cx + s * 0.09f, cy + s * 0.18f);
        p.lineTo(cx + s * 0.20f, cy + s * 0.18f);
        c.drawPath(p, road);
    }

    private static void drawResidentialIcon(Canvas c, float cx, float cy, float s, boolean isEnd) {
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.rgb(26, 104, 208));
        c.drawRoundRect(new RectF(cx - s * 0.40f, cy - s * 0.36f, cx + s * 0.40f, cy + s * 0.36f), s * 0.09f, s * 0.09f, bg);
        Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        fg.setColor(Color.WHITE);
        Path house = new Path();
        house.moveTo(cx - s * 0.08f, cy - s * 0.20f);
        house.lineTo(cx + s * 0.22f, cy + s * 0.02f);
        house.lineTo(cx + s * 0.16f, cy + s * 0.20f);
        house.lineTo(cx - s * 0.22f, cy + s * 0.20f);
        house.lineTo(cx - s * 0.22f, cy - s * 0.02f);
        house.close();
        c.drawPath(house, fg);
        if (isEnd) {
            Paint slash = new Paint(Paint.ANTI_ALIAS_FLAG);
            slash.setColor(Color.rgb(235, 36, 36));
            slash.setStrokeWidth(Math.max(2.2f, s * 0.095f));
            c.drawLine(cx - s * 0.32f, cy + s * 0.28f, cx + s * 0.32f, cy - s * 0.28f, slash);
        }
    }

    private static void drawSchoolZoneIcon(Canvas c, float cx, float cy, float s) {
        drawEmptyWarningTriangle(c, cx, cy, s * 0.45f, Color.rgb(255, 208, 20));
        Paint kids = new Paint(Paint.ANTI_ALIAS_FLAG);
        kids.setColor(Color.rgb(20, 24, 32));
        c.drawCircle(cx - s * 0.06f, cy - s * 0.02f, s * 0.06f, kids);
        c.drawCircle(cx + s * 0.08f, cy + s * 0.03f, s * 0.05f, kids);
        c.drawRoundRect(new RectF(cx - s * 0.10f, cy + s * 0.05f, cx - s * 0.01f, cy + s * 0.24f), s * 0.02f, s * 0.02f, kids);
        c.drawRoundRect(new RectF(cx + s * 0.04f, cy + s * 0.09f, cx + s * 0.12f, cy + s * 0.24f), s * 0.02f, s * 0.02f, kids);
    }

    private static void drawWeatherWarningIcon(Canvas c, float cx, float cy, float s) {
        drawEmptyWarningTriangle(c, cx, cy, s * 0.45f, Color.rgb(235, 246, 255));
        Paint drop = new Paint(Paint.ANTI_ALIAS_FLAG);
        drop.setColor(Color.rgb(30, 128, 232));
        c.drawCircle(cx - s * 0.07f, cy + s * 0.14f, s * 0.06f, drop);
        c.drawCircle(cx + s * 0.08f, cy + s * 0.08f, s * 0.06f, drop);
    }

    private static void drawRedProhibitRingWithGlyph(Canvas c, float cx, float cy, float s, String glyph) {
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.WHITE);
        c.drawCircle(cx, cy, s * 0.44f, bg);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2.2f, s * 0.095f));
        ring.setColor(Color.rgb(225, 30, 30));
        c.drawCircle(cx, cy, s * 0.39f, ring);
        Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        body.setColor(Color.rgb(30, 34, 42));
        if ("M".equals(glyph)) {
            c.drawCircle(cx, cy - s * 0.08f, s * 0.07f, body);
            c.drawRoundRect(new RectF(cx - s * 0.06f, cy, cx + s * 0.06f, cy + s * 0.22f), s * 0.03f, s * 0.03f, body);
        } else {
            c.drawRoundRect(new RectF(cx - s * 0.19f, cy - s * 0.06f, cx + s * 0.19f, cy + s * 0.13f), s * 0.05f, s * 0.05f, body);
        }
    }

    private static void drawTurnOrStopProhibitIcon(Canvas c, float cx, float cy, float s, int type) {
        if (type == 36) {
            Paint stop = new Paint(Paint.ANTI_ALIAS_FLAG);
            stop.setColor(Color.rgb(220, 32, 32));
            c.drawCircle(cx, cy, s * 0.44f, stop);
            Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
            txt.setColor(Color.WHITE);
            txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            txt.setTextAlign(Paint.Align.CENTER);
            txt.setTextSize(s * 0.24f);
            Paint.FontMetrics fm = txt.getFontMetrics();
            c.drawText("STOP", cx, cy - (fm.ascent + fm.descent) / 2f, txt);
            return;
        }
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.WHITE);
        c.drawCircle(cx, cy, s * 0.44f, bg);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2.2f, s * 0.095f));
        ring.setColor(Color.rgb(225, 30, 30));
        c.drawCircle(cx, cy, s * 0.39f, ring);
        Paint slash = new Paint(Paint.ANTI_ALIAS_FLAG);
        slash.setColor(Color.rgb(225, 30, 30));
        slash.setStrokeWidth(Math.max(2.2f, s * 0.085f));
        c.drawLine(cx - s * 0.24f, cy - s * 0.24f, cx + s * 0.24f, cy + s * 0.24f, slash);
    }

    private static void drawLaneOrBridgeWarningIcon(Canvas c, float cx, float cy, float s) {
        drawEmptyWarningTriangle(c, cx, cy, s * 0.45f, Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.rgb(30, 34, 42));
        p.setStrokeWidth(Math.max(2f, s * 0.07f));
        c.drawLine(cx - s * 0.14f, cy + s * 0.22f, cx - s * 0.06f, cy - s * 0.04f, p);
        c.drawLine(cx + s * 0.14f, cy + s * 0.22f, cx + s * 0.06f, cy - s * 0.04f, p);
    }

    private static void drawEmptyWarningTriangle(Canvas c, float cx, float cy, float r, int fillColor) {
        Path tri = new Path();
        tri.moveTo(cx, cy - r);
        tri.lineTo(cx + r * 0.95f, cy + r * 0.8f);
        tri.lineTo(cx - r * 0.95f, cy + r * 0.8f);
        tri.close();

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(fillColor);
        c.drawPath(tri, fill);

        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(2.2f, r * 0.16f));
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(Color.rgb(215, 32, 32));
        c.drawPath(tri, stroke);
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
