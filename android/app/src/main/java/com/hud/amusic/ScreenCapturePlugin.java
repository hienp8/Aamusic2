package com.hud.amusic;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "ScreenCapture")
public class ScreenCapturePlugin extends Plugin {

    private final ExecutorService workerPool = Executors.newCachedThreadPool();

    @Override
    public void load() {
        super.load();
        AutoBridge.get().init(getContext());
        HudTelemetryHub.get(getContext()).ensureInitialized();
        HudCaptureManager.get(getContext()).setFrameListener(payload -> notifyListeners("captureFrame", payload));
        HudTelemetryHub.get(getContext()).setUiListener(payload -> notifyListeners("telemetryStatus", payload));
    }

    @Override
    protected void handleOnDestroy() {
        // Detach UI frame listener without killing background HUD capture while Android Auto is active
        HudCaptureManager.get(getContext()).setFrameListener(null);
        HudTelemetryHub.get(getContext()).setUiListener(null);
        AdasA500sManager.get(getContext()).setEmitPreview(false);
        workerPool.shutdownNow();
        super.handleOnDestroy();
    }

    private void applyConfigFromCall(PluginCall call) {
        HudCaptureManager.get(getContext()).applyConfig(
                call.getString("pkg"),
                call.getBoolean("capBand"),
                call.getBoolean("capPrivate"),
                call.getDouble("capX"),
                call.getDouble("capY"),
                call.getDouble("capS"),
                call.getDouble("capRx"),
                call.getDouble("capRy"),
                call.getDouble("capRw"),
                call.getDouble("capBandPos"),
                call.getBoolean("includeRaw"),
                call.getInt("intervalMs")
        );
    }

    @PluginMethod
    public void getInstalledApps(PluginCall call) {
        workerPool.execute(() -> {
            try {
                PackageManager pm = getContext().getPackageManager();
                Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> resolved = pm.queryIntentActivities(mainIntent, 0);

                Set<String> seen = new HashSet<>();
                List<AppItem> list = new ArrayList<>();
                String selfPkg = getContext().getPackageName();

                for (ResolveInfo ri : resolved) {
                    if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg.equals(selfPkg) || seen.contains(pkg)) continue;
                    seen.add(pkg);
                    CharSequence labelCs = ri.loadLabel(pm);
                    String label = labelCs != null ? labelCs.toString().trim() : pkg;
                    list.add(new AppItem(label, pkg));
                }

                Collections.sort(list, (a, b) -> {
                    int pa = priorityRank(a.label, a.pkg);
                    int pb = priorityRank(b.label, b.pkg);
                    if (pa != pb) return Integer.compare(pa, pb);
                    return a.label.compareToIgnoreCase(b.label);
                });

                JSArray apps = new JSArray();
                for (AppItem item : list) {
                    JSObject obj = new JSObject();
                    obj.put("label", item.label);
                    obj.put("pkg", item.pkg);
                    apps.put(obj);
                }

                JSObject ret = new JSObject();
                ret.put("apps", apps);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("APPS_ERR: " + e.getMessage());
            }
        });
    }

    private static int priorityRank(String label, String pkg) {
        String s = (label + " " + pkg).toLowerCase(Locale.ROOT);
        if (s.contains("speed") || s.contains("tốc độ") || s.contains("hud")) return 0;
        if (s.contains("vietmap") || s.contains("gofa")) return 1;
        if (s.contains("maps")) return 2;
        if (s.contains("navitel") || s.contains("waze") || s.contains("gps")) return 3;
        return 4;
    }

    @PluginMethod
    public void checkRoot(PluginCall call) {
        workerPool.execute(() -> {
            HudCaptureManager.RootRes res = HudCaptureManager.runRootCmd("id", 4000);
            JSObject ret = new JSObject();
            ret.put("granted", res.ok && res.out.contains("uid=0"));
            ret.put("detail", res.out.isEmpty() ? res.err : res.out);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void updateConfig(PluginCall call) {
        applyConfigFromCall(call);
        HudCaptureManager.get(getContext()).updateCropAsync(() -> {
            JSObject ret = new JSObject();
            ret.put("updated", true);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void getCaptureStatus(PluginCall call) {
        workerPool.execute(() -> {
            HudCaptureManager mgr = HudCaptureManager.get(getContext());
            HudCaptureManager.RootRes res = HudCaptureManager.runRootCmd("id", 2500);
            boolean rootGranted = res.ok && res.out.contains("uid=0");
            boolean accEnabled = AmusicCaptureAccessibilityService.isReady()
                    || AmusicCaptureAccessibilityService.isServiceEnabled(getContext());
            JSObject ret = new JSObject();
            ret.put("rootGranted", rootGranted);
            ret.put("accessibilityEnabled", accEnabled);
            ret.put("accessibilitySupported", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
            ret.put("capturing", mgr.isCapturing());
            ret.put("mode", mgr.getActiveMode());
            ret.put("vdDisplayId", mgr.getVdDisplayId());
            ret.put("vdFlags", mgr.getVdDisplayFlags());
            ret.put("vdState", mgr.getVdDisplayState());
            ret.put("diag", mgr.getLastDiag());
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void openAccessibilitySettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("opened", false);
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void openAppInfoSettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + getContext().getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("opened", false);
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void startCapture(PluginCall call) {
        HudCaptureManager mgr = HudCaptureManager.get(getContext());
        String prevPkg = mgr.getActivePkg();
        if (prevPkg.isEmpty()) {
            prevPkg = AutoBridge.get().getPlaybackCopy().capPkg;
        }
        boolean prevPriv = mgr.isCapPrivate();
        applyConfigFromCall(call);
        boolean autoLaunch = Boolean.TRUE.equals(call.getBoolean("autoLaunch"));
        mgr.startCaptureWithExplicitPkgAsync(prevPkg, prevPriv, autoLaunch, res -> {
            JSObject ret = new JSObject();
            ret.put("started", res.started);
            ret.put("mode", res.mode);
            ret.put("accessibilityEnabled", res.accessibilityEnabled);
            ret.put("needAccessibility", res.needAccessibility);
            ret.put("needProjection", res.needProjection);
            ret.put("message", res.message);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void requestProjectionCapture(PluginCall call) {
        applyConfigFromCall(call);
        MediaProjectionManager mpm = (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            call.reject("NO_MEDIA_PROJECTION_SERVICE");
            return;
        }
        Intent captureIntent = mpm.createScreenCaptureIntent();
        startActivityForResult(call, captureIntent, "onProjectionResult");
    }

    @ActivityCallback
    private void onProjectionResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
            call.reject("CANCELLED");
            return;
        }

        boolean autoLaunch = Boolean.TRUE.equals(call.getBoolean("autoLaunch"));
        HudCaptureManager.get(getContext()).attachMediaProjectionResultAsync(
                result.getResultCode(),
                result.getData(),
                autoLaunch,
                res -> {
                    if (!res.started) {
                        call.reject(res.message);
                        return;
                    }
                    JSObject ret = new JSObject();
                    ret.put("started", true);
                    ret.put("mode", res.mode);
                    ret.put("message", res.message);
                    call.resolve(ret);
                }
        );
    }

    @PluginMethod
    public void captureOnce(PluginCall call) {
        applyConfigFromCall(call);
        HudCaptureManager.get(getContext()).captureOnceAsync(call::resolve);
    }

    @PluginMethod
    public void stopCapture(PluginCall call) {
        HudCaptureManager.get(getContext()).stopAndKillTargetApp(() -> {
            JSObject ret = new JSObject();
            ret.put("stopped", true);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void configureTelemetry(PluginCall call) {
        Context ctx = getContext();
        HudTelemetryHub hub = HudTelemetryHub.get(ctx);
        hub.ensureInitialized();

        String trafficMode = call.getString("trafficMode", "off");
        Boolean standaloneArt = call.getBoolean("standaloneArt", true);
        boolean aaFullLimitCover = Boolean.TRUE.equals(call.getBoolean("aaFullLimitCover"));
        boolean adasEnabled = Boolean.TRUE.equals(call.getBoolean("adasEnabled"));
        String rtspUrl = call.getString("adasRtspUrl", "");
        String adasRule = call.getString("adasRule", "law_max");
        Double distScale = call.getDouble("adasDistanceScale", 1.0);
        Double laneCenter = call.getDouble("adasLaneCenterX", 0.5);
        Double laneWidth = call.getDouble("adasLaneWidthScale", 1.0);
        boolean voiceAlert = !Boolean.FALSE.equals(call.getBoolean("adasVoiceAlert", true));
        boolean emitPreview = Boolean.TRUE.equals(call.getBoolean("emitPreview", false));

        hub.setStandaloneArtEnabled(standaloneArt == null || standaloneArt);
        AutoBridge.get().setFullLimitCover(aaFullLimitCover, false);
        TrafficShareManager tsm = TrafficShareManager.get(ctx);
        tsm.setSourceMode(trafficMode);
        if (Boolean.TRUE.equals(standaloneArt) && !"off".equalsIgnoreCase(trafficMode) && AutoBridge.get().isAaConnected()) {
            tsm.ensureAppsLaunchedForAuto(trafficMode);
        }
        hub.requestRefresh();
        AdasA500sManager adas = AdasA500sManager.get(ctx);
        adas.setEmitPreview(emitPreview);
        adas.configure(
                adasEnabled,
                rtspUrl,
                adasRule,
                distScale != null ? distScale : 1.0,
                laneCenter != null ? laneCenter : 0.5,
                laneWidth != null ? laneWidth : 1.0,
                voiceAlert
        );

        call.resolve(hub.buildStatusObject(true));
    }

    @PluginMethod
    public void getTelemetryStatus(PluginCall call) {
        HudTelemetryHub hub = HudTelemetryHub.get(getContext());
        hub.ensureInitialized();
        call.resolve(hub.buildStatusObject(true));
    }

    @PluginMethod
    public void requestTrafficAccess(PluginCall call) {
        String source = call.getString("source", "waze");
        Intent intent = TrafficShareManager.get(getContext()).buildRequestAccessIntent(source);
        try {
            startActivityForResult(call, intent, "onTrafficAccessResult");
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("opened", false);
            ret.put("granted", false);
            ret.put("message", e.getMessage());
            call.resolve(ret);
        }
    }

    @ActivityCallback
    private void onTrafficAccessResult(PluginCall call, ActivityResult result) {
        TrafficShareManager.get(getContext()).refreshAfterGrant();
        if (call == null) return;
        boolean granted = result != null && result.getResultCode() == Activity.RESULT_OK;
        JSObject ret = new JSObject();
        ret.put("opened", true);
        ret.put("granted", granted);
        call.resolve(ret);
    }

    @PluginMethod
    public void pairA500s(PluginCall call) {
        AdasA500sManager.get(getContext()).pairA500sAsync((ok, message) -> {
            JSObject ret = new JSObject();
            ret.put("ok", ok);
            ret.put("message", message);
            call.resolve(ret);
        });
    }

    private static class AppItem {
        final String label;
        final String pkg;

        AppItem(String label, String pkg) {
            this.label = label;
            this.pkg = pkg;
        }
    }
}
