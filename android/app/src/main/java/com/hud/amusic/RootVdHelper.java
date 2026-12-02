package com.hud.amusic;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.system.Os;
import android.view.Display;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;

/**
 * Standalone privileged helper launched via `su -c "CLASSPATH=... app_process /system/bin com.hud.amusic.RootVdHelper ..."`.
 * Drops UID to 1000 (SYSTEM_UID, owning "android") when requested so DisplayManagerService
 * grants trusted VirtualDisplay creation with its own unlocked DisplayGroup, keeping
 * navigation/speed apps rendering smoothly even while Display 0 is locked/off.
 */
public final class RootVdHelper {

    private static final int FLAG_PUBLIC = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC;
    private static final int FLAG_PRESENTATION = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION;
    private static final int FLAG_OWN_CONTENT_ONLY = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
    private static final int FLAG_CAN_SHOW_WITH_INSECURE_KEYGUARD = 1 << 5;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;

    private static volatile boolean running = true;
    private static volatile VirtualDisplay virtualDisplay;
    private static volatile ImageReader imageReader;
    private static volatile ServerSocket serverSocket;
    private static final Object frameLock = new Object();
    private static volatile byte[] latestJpeg = null;
    private static volatile long lastEncodeMs = 0L;
    private static volatile int frameSeq = 0;
    private static volatile String lastCreateErr = "";
    private static volatile int usedCreateFlags = 0;
    private static volatile PowerManager.WakeLock vdWakeLock = null;

    private static final class FakeContext extends ContextWrapper {
        private final String pkg;

        FakeContext(Context base, String pkg) {
            super(base);
            this.pkg = pkg;
        }

        @Override
        public String getPackageName() {
            return pkg;
        }

        @Override
        public String getOpPackageName() {
            return pkg;
        }

        @Override
        public String getAttributionTag() {
            return null;
        }

        @Override
        public AttributionSource getAttributionSource() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    return new AttributionSource.Builder(Process.myUid())
                            .setPackageName(pkg)
                            .build();
                } catch (Throwable ignored) {
                }
            }
            return super.getAttributionSource();
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public Context createAttributionContext(String attributionTag) {
            return this;
        }
    }

    public static void main(String[] args) {
        int width = 540;
        int height = 960;
        int dpi = 240;
        int requestedUid = -1;
        boolean requireUnlocked = false;
        if (args != null) {
            int posIdx = 0;
            for (String a : args) {
                if (a == null) continue;
                if ("--require-unlocked".equals(a)) {
                    requireUnlocked = true;
                    continue;
                }
                if (a.startsWith("--uid=")) {
                    try {
                        requestedUid = Integer.parseInt(a.substring(6).trim());
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
                try {
                    int val = Integer.parseInt(a.trim());
                    if (posIdx == 0) width = Math.max(320, Math.min(1080, val));
                    else if (posIdx == 1) height = Math.max(480, Math.min(1920, val));
                    else if (posIdx == 2) dpi = Math.max(120, Math.min(480, val));
                    posIdx++;
                } catch (Throwable ignored) {
                }
            }
        }

        // Drop to requested UID (e.g. 1000=system or 2000=shell) BEFORE Binder/Looper/ActivityThread init
        if (requestedUid > 0 && Process.myUid() == 0) {
            try {
                Os.setgid(requestedUid);
                Os.setuid(requestedUid);
            } catch (Throwable t) {
                System.out.println("VD_ERR:SETUID_" + requestedUid + ":" + t.getMessage());
                System.out.flush();
                System.exit(1);
                return;
            }
        }

        try {
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper();
            }
        } catch (Throwable ignored) {
        }

        HandlerThread imgThread = null;
        try {
            imgThread = new HandlerThread("RootVdImg");
            imgThread.start();
            Handler imgHandler = new Handler(imgThread.getLooper());

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
            imageReader.setOnImageAvailableListener(reader -> {
                Image img = null;
                Bitmap bmp = null;
                try {
                    img = reader.acquireLatestImage();
                    if (img == null) return;
                    long now = System.currentTimeMillis();
                    if (latestJpeg != null && now - lastEncodeMs < 240L) {
                        return;
                    }
                    bmp = extractBitmap(img);
                    img.close();
                    img = null;
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        bmp.compress(Bitmap.CompressFormat.JPEG, 90, bos);
                        byte[] bytes = bos.toByteArray();
                        if (bytes.length > 64) {
                            synchronized (frameLock) {
                                latestJpeg = bytes;
                                lastEncodeMs = now;
                                frameSeq++;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (bmp != null && !bmp.isRecycled()) {
                        try {
                            bmp.recycle();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (img != null) {
                        try {
                            img.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, imgHandler);

            virtualDisplay = createPrivilegedVirtualDisplay(width, height, dpi, imageReader.getSurface(), imgHandler, requireUnlocked);
            if (virtualDisplay == null) {
                String detail = lastCreateErr != null && !lastCreateErr.isEmpty() ? lastCreateErr : "CREATE_FAILED";
                System.out.println("VD_ERR:UID" + Process.myUid() + ":" + detail);
                System.out.flush();
                cleanup();
                System.exit(1);
                return;
            }
            Display disp = virtualDisplay.getDisplay();
            int displayId = disp != null ? disp.getDisplayId() : -1;
            int dispFlags = disp != null ? disp.getFlags() : 0;
            int dispState = disp != null ? disp.getState() : -1;
            if (displayId <= 0) {
                System.out.println("VD_ERR:INVALID_DISPLAY_ID:" + displayId);
                System.out.flush();
                cleanup();
                System.exit(1);
                return;
            }

            serverSocket = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            int port = serverSocket.getLocalPort();

            Thread stdinWatcher = new Thread(() -> {
                try {
                    while (running) {
                        int b = System.in.read();
                        if (b == -1) break;
                    }
                } catch (Throwable ignored) {
                }
                running = false;
                cleanup();
                System.exit(0);
            }, "RootVdStdin");
            stdinWatcher.setDaemon(true);
            stdinWatcher.start();

            Thread acceptThread = new Thread(() -> {
                while (running && serverSocket != null && !serverSocket.isClosed()) {
                    Socket client = null;
                    try {
                        client = serverSocket.accept();
                        handleClient(client);
                    } catch (Throwable ignored) {
                    } finally {
                        if (client != null) {
                            try {
                                client.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }, "RootVdAccept");
            acceptThread.setDaemon(true);
            acceptThread.start();

            System.out.println("VD_READY:" + displayId + ":" + port + ":" + Process.myUid()
                    + ":" + dispFlags + ":" + dispState + ":" + usedCreateFlags);
            System.out.flush();

            Looper.loop();
        } catch (Throwable t) {
            System.out.println("VD_ERR:" + t.getClass().getSimpleName() + ":" + t.getMessage());
            System.out.flush();
        } finally {
            running = false;
            cleanup();
            if (imgThread != null) {
                try {
                    imgThread.quitSafely();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void handleClient(Socket client) {
        try {
            client.setSoTimeout(3000);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream()));
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            String line;
            while (running && (line = in.readLine()) != null) {
                String cmd = line.trim();
                if ("QUIT".equalsIgnoreCase(cmd)) {
                    out.writeInt(0);
                    out.flush();
                    running = false;
                    cleanup();
                    System.exit(0);
                    return;
                }
                if ("INFO".equalsIgnoreCase(cmd)) {
                    Display d = virtualDisplay != null ? virtualDisplay.getDisplay() : null;
                    int dState = d != null ? d.getState() : -1;
                    int dFlags = d != null ? d.getFlags() : 0;
                    int seq;
                    long encMs;
                    synchronized (frameLock) {
                        seq = frameSeq;
                        encMs = lastEncodeMs;
                    }
                    long ageMs = encMs > 0L ? Math.max(0L, System.currentTimeMillis() - encMs) : -1L;
                    String info = "INFO:" + dState + ":" + dFlags + ":" + seq + ":" + ageMs
                            + ":" + Process.myUid() + ":" + usedCreateFlags + "\n";
                    out.write(info.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if ("CAP2".equalsIgnoreCase(cmd)) {
                    byte[] data;
                    int seq;
                    long encMs;
                    synchronized (frameLock) {
                        data = latestJpeg;
                        seq = frameSeq;
                        encMs = lastEncodeMs;
                    }
                    long ageMs = encMs > 0L ? Math.max(0L, System.currentTimeMillis() - encMs) : Long.MAX_VALUE;
                    out.writeInt(seq);
                    out.writeLong(ageMs);
                    if (data == null || data.length == 0) {
                        out.writeInt(0);
                    } else {
                        out.writeInt(data.length);
                        out.write(data);
                    }
                    out.flush();
                } else if ("CAP".equalsIgnoreCase(cmd)) {
                    byte[] data;
                    synchronized (frameLock) {
                        data = latestJpeg;
                    }
                    if (data == null || data.length == 0) {
                        out.writeInt(0);
                    } else {
                        out.writeInt(data.length);
                        out.write(data);
                    }
                    out.flush();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String unwrapThrowable(Throwable t) {
        if (t == null) return "";
        if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getTargetException() != null) {
            t = ((InvocationTargetException) t).getTargetException();
        }
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg != null && !msg.isEmpty() ? ":" + msg : "");
    }

    private static void recordErr(String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (lastCreateErr == null || lastCreateErr.isEmpty()) {
            lastCreateErr = msg;
        }
    }

    private static Context resolveSystemContext() {
        StringBuilder errs = new StringBuilder();
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object at = null;
            try {
                Method curAt = atClass.getMethod("currentActivityThread");
                at = curAt.invoke(null);
            } catch (Throwable t) {
                errs.append("curAt:").append(unwrapThrowable(t)).append(";");
            }
            if (at == null) {
                try {
                    Method sysMain = atClass.getMethod("systemMain");
                    at = sysMain.invoke(null);
                } catch (Throwable t) {
                    errs.append("sysMain:").append(unwrapThrowable(t)).append(";");
                }
            }
            if (at != null) {
                try {
                    Method getCtx = atClass.getMethod("getSystemContext");
                    Object ctx = getCtx.invoke(at);
                    if (ctx instanceof Context) return (Context) ctx;
                } catch (Throwable t) {
                    errs.append("getSysCtx:").append(unwrapThrowable(t)).append(";");
                }
            }
            try {
                Object inst = at;
                if (inst == null) {
                    Constructor<?> ctor = atClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    inst = ctor.newInstance();
                }
                Class<?> ciClass = Class.forName("android.app.ContextImpl");
                Method createSys = ciClass.getDeclaredMethod("createSystemContext", atClass);
                createSys.setAccessible(true);
                Object ctx = createSys.invoke(null, inst);
                if (ctx instanceof Context) return (Context) ctx;
            } catch (Throwable t) {
                errs.append("createSysCtx:").append(unwrapThrowable(t)).append(";");
            }
            if (at == null) {
                try {
                    Constructor<?> ctor = atClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    Object inst = ctor.newInstance();
                    Method attach = atClass.getDeclaredMethod("attach", boolean.class, long.class);
                    attach.setAccessible(true);
                    attach.invoke(inst, false, 0L);
                    Method getCtx = atClass.getMethod("getSystemContext");
                    Object ctx = getCtx.invoke(inst);
                    if (ctx instanceof Context) return (Context) ctx;
                } catch (Throwable t) {
                    errs.append("attach:").append(unwrapThrowable(t));
                }
            }
        } catch (Throwable t) {
            errs.append("resolveCtx:").append(unwrapThrowable(t));
        }
        recordErr(errs.toString());
        return null;
    }

    private static VirtualDisplay createPrivilegedVirtualDisplay(
            int width,
            int height,
            int dpi,
            Surface surface,
            Handler handler,
            boolean requireUnlocked
    ) {
        Context baseCtx = resolveSystemContext();
        acquireVdWakeLock(baseCtx);
        if (baseCtx == null) {
            recordErr("BASE_CTX_NULL");
            return null;
        }
        lastCreateErr = "";
        int uid = Process.myUid();
        String[] pkgCandidates;
        if (uid == 1000) {
            pkgCandidates = new String[]{"android", "com.android.shell"};
        } else if (uid == 2000) {
            pkgCandidates = new String[]{"com.android.shell", "android"};
        } else {
            pkgCandidates = new String[]{"android", "com.android.shell", "root"};
        }

        int[] unlockedFlags = new int[]{
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT
                        | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED
                        | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED
                        | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH
                        | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT
                        | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH
                        | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_SUPPORTS_TOUCH | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED,
                FLAG_PUBLIC | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED
        };

        int[] fallbackFlags = new int[]{
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_DESTROY_CONTENT_ON_REMOVAL
                        | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED
                        | FLAG_CAN_SHOW_WITH_INSECURE_KEYGUARD,
                FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH,
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY,
                FLAG_PUBLIC
        };

        int[] flagCandidates;
        if (requireUnlocked) {
            flagCandidates = unlockedFlags;
        } else {
            flagCandidates = new int[unlockedFlags.length + fallbackFlags.length];
            System.arraycopy(unlockedFlags, 0, flagCandidates, 0, unlockedFlags.length);
            System.arraycopy(fallbackFlags, 0, flagCandidates, unlockedFlags.length, fallbackFlags.length);
        }

        VirtualDisplay.Callback vdCallback = new VirtualDisplay.Callback() {
        };

        try {
            Class<?> dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dmg = dmgClass.getMethod("getInstance").invoke(null);
            if (dmg == null) {
                recordErr("DMG_NULL");
                return null;
            }

            Method[] methods = dmgClass.getMethods();
            Executor inlineExec = Runnable::run;

            for (int flags : flagCandidates) {
                for (String pkg : pkgCandidates) {
                    Context ctx = new FakeContext(baseCtx, pkg);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        VirtualDisplayConfig cfg = new VirtualDisplayConfig.Builder("AmusicHUD", width, height, dpi)
                                .setFlags(flags)
                                .setSurface(surface)
                                .build();
                        for (Method m : methods) {
                            if (!"createVirtualDisplay".equals(m.getName())) continue;
                            Class<?>[] p = m.getParameterTypes();
                            boolean hasCfg = false;
                            for (Class<?> pt : p) {
                                if (VirtualDisplayConfig.class.isAssignableFrom(pt)) {
                                    hasCfg = true;
                                    break;
                                }
                            }
                            if (!hasCfg) continue;
                            try {
                                Object[] invokeArgs = new Object[p.length];
                                boolean usedCtx = false;
                                for (int k = 0; k < p.length; k++) {
                                    if (Context.class.isAssignableFrom(p[k])) {
                                        invokeArgs[k] = usedCtx ? null : ctx;
                                        usedCtx = true;
                                    } else if (VirtualDisplayConfig.class.isAssignableFrom(p[k])) {
                                        invokeArgs[k] = cfg;
                                    } else if (VirtualDisplay.Callback.class.isAssignableFrom(p[k])) {
                                        invokeArgs[k] = vdCallback;
                                    } else if (p[k] == Handler.class) {
                                        invokeArgs[k] = handler;
                                    } else if (p[k] == Executor.class) {
                                        invokeArgs[k] = inlineExec;
                                    } else {
                                        invokeArgs[k] = null;
                                    }
                                }
                                Object res = m.invoke(dmg, invokeArgs);
                                if (res instanceof VirtualDisplay) {
                                    usedCreateFlags = flags;
                                    return (VirtualDisplay) res;
                                }
                            } catch (Throwable t) {
                                recordErr(pkg + "(f=" + flags + "):" + unwrapThrowable(t));
                            }
                        }
                    }

                    for (Method m : methods) {
                        if (!"createVirtualDisplay".equals(m.getName())) continue;
                        Class<?>[] p = m.getParameterTypes();
                        if (p.length >= 10
                                && Context.class.isAssignableFrom(p[0])
                                && p[2] == String.class
                                && p[3] == int.class
                                && p[6] == Surface.class) {
                            try {
                                Object[] invokeArgs = new Object[p.length];
                                invokeArgs[0] = ctx;
                                invokeArgs[1] = null;
                                invokeArgs[2] = "AmusicHUD";
                                invokeArgs[3] = width;
                                invokeArgs[4] = height;
                                invokeArgs[5] = dpi;
                                invokeArgs[6] = surface;
                                invokeArgs[7] = flags;
                                invokeArgs[8] = vdCallback;
                                invokeArgs[9] = p[9] == Executor.class ? inlineExec : handler;
                                for (int k = 10; k < p.length; k++) {
                                    invokeArgs[k] = null;
                                }
                                Object res = m.invoke(dmg, invokeArgs);
                                if (res instanceof VirtualDisplay) {
                                    usedCreateFlags = flags;
                                    return (VirtualDisplay) res;
                                }
                            } catch (Throwable t) {
                                recordErr(pkg + "(legacy,f=" + flags + "):" + unwrapThrowable(t));
                            }
                        }
                    }
                }
            }

            // Fallback via DisplayManager directly if available on API 33+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for (int flags : flagCandidates) {
                    for (String pkg : pkgCandidates) {
                        Context fake = new FakeContext(baseCtx, pkg);
                        DisplayManager dm = (DisplayManager) fake.getSystemService(Context.DISPLAY_SERVICE);
                        if (dm == null) continue;
                        try {
                            VirtualDisplayConfig cfg = new VirtualDisplayConfig.Builder("AmusicHUD", width, height, dpi)
                                    .setFlags(flags)
                                    .setSurface(surface)
                                    .build();
                            VirtualDisplay vd = dm.createVirtualDisplay(cfg, handler, vdCallback);
                            if (vd != null) {
                                usedCreateFlags = flags;
                                return vd;
                            }
                        } catch (Throwable t) {
                            recordErr("DM33(" + pkg + ",f=" + flags + "):" + unwrapThrowable(t));
                        }
                        try {
                            VirtualDisplay vd = dm.createVirtualDisplay(
                                    "AmusicHUD", width, height, dpi, surface, flags, vdCallback, handler
                            );
                            if (vd != null) {
                                usedCreateFlags = flags;
                                return vd;
                            }
                        } catch (Throwable t) {
                            recordErr("DM(" + pkg + ",f=" + flags + "):" + unwrapThrowable(t));
                        }
                    }
                }
            }
        } catch (Throwable t) {
            recordErr("TOP:" + unwrapThrowable(t));
        }
        return null;
    }

    private static Bitmap extractBitmap(Image img) {
        if (img == null) return null;
        try {
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return null;
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int width = img.getWidth();
            int height = img.getHeight();
            int rowPadding = rowStride - pixelStride * width;
            Bitmap temp = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
            temp.copyPixelsFromBuffer(buffer);
            if (rowPadding == 0) {
                return temp;
            }
            Bitmap cropped = Bitmap.createBitmap(temp, 0, 0, width, height);
            temp.recycle();
            return cropped;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isMostlyBlack(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return true;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return true;
        for (int yi = 1; yi <= 9; yi++) {
            for (int xi = 1; xi <= 9; xi++) {
                int px = bmp.getPixel((w * xi) / 10, (h * yi) / 10);
                if (Color.red(px) > 8 || Color.green(px) > 8 || Color.blue(px) > 8) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void acquireVdWakeLock(Context ctx) {
        if (ctx == null) return;
        try {
            if (vdWakeLock != null && vdWakeLock.isHeld()) return;
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                vdWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Amusic::RootVdLock");
                vdWakeLock.setReferenceCounted(false);
                vdWakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void cleanup() {
        if (vdWakeLock != null) {
            try {
                if (vdWakeLock.isHeld()) vdWakeLock.release();
            } catch (Throwable ignored) {
            }
            vdWakeLock = null;
        }
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (Throwable ignored) {
            }
            serverSocket = null;
        }
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Throwable ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Throwable ignored) {
            }
            imageReader = null;
        }
    }
}
