package com.hud.amusic;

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
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.Display;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;

/**
 * Standalone privileged helper launched via `su -c "CLASSPATH=... app_process /system/bin com.hud.amusic.RootVdHelper ..."`.
 * Runs under uid=0 (or uid=2000) so it holds system permissions to create a PUBLIC off-screen VirtualDisplay
 * that keeps rendering target navigation/speed apps even when the physical screen (Display 0) is locked/off.
 */
public final class RootVdHelper {

    private static final int FLAG_PUBLIC = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC;
    private static final int FLAG_PRESENTATION = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION;
    private static final int FLAG_OWN_CONTENT_ONLY = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_TRUSTED = 1 << 10;

    private static volatile boolean running = true;
    private static volatile VirtualDisplay virtualDisplay;
    private static volatile ImageReader imageReader;
    private static volatile ServerSocket serverSocket;
    private static final Object frameLock = new Object();
    private static volatile byte[] latestJpeg = null;
    private static volatile long lastEncodeMs = 0L;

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
        try {
            if (args != null && args.length >= 2) {
                width = Math.max(320, Math.min(1080, Integer.parseInt(args[0])));
                height = Math.max(480, Math.min(1920, Integer.parseInt(args[1])));
            }
            if (args != null && args.length >= 3) {
                dpi = Math.max(120, Math.min(480, Integer.parseInt(args[2])));
            }
        } catch (Throwable ignored) {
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

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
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

            virtualDisplay = createPrivilegedVirtualDisplay(width, height, dpi, imageReader.getSurface(), imgHandler);
            if (virtualDisplay == null) {
                System.out.println("VD_ERR:CREATE_FAILED");
                System.out.flush();
                cleanup();
                System.exit(1);
                return;
            }
            Display disp = virtualDisplay.getDisplay();
            int displayId = disp != null ? disp.getDisplayId() : -1;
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

            System.out.println("VD_READY:" + displayId + ":" + port);
            System.out.flush();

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
                if ("CAP".equalsIgnoreCase(cmd)) {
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

    private static Context resolveSystemContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object at = null;
            try {
                Method sysMain = atClass.getMethod("systemMain");
                at = sysMain.invoke(null);
            } catch (Throwable ignored) {
            }
            if (at == null) {
                try {
                    Method curAt = atClass.getMethod("currentActivityThread");
                    at = curAt.invoke(null);
                } catch (Throwable ignored) {
                }
            }
            if (at != null) {
                Method getCtx = atClass.getMethod("getSystemContext");
                Object ctx = getCtx.invoke(at);
                if (ctx instanceof Context) return (Context) ctx;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static VirtualDisplay createPrivilegedVirtualDisplay(
            int width,
            int height,
            int dpi,
            Surface surface,
            Handler handler
    ) {
        Context baseCtx = resolveSystemContext();
        int uid = Process.myUid();
        String[] pkgCandidates = uid == 2000
                ? new String[]{"com.android.shell", "root", "android"}
                : new String[]{"root", "com.android.shell", "android"};

        int[] flagCandidates = new int[]{
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_TRUSTED,
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH,
                FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY,
                FLAG_PUBLIC | FLAG_PRESENTATION
        };

        try {
            Class<?> dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dmg = dmgClass.getMethod("getInstance").invoke(null);
            if (dmg == null) return null;

            Method[] methods = dmgClass.getMethods();
            Executor inlineExec = Runnable::run;

            for (String pkg : pkgCandidates) {
                Context ctx = baseCtx != null ? new FakeContext(baseCtx, pkg) : null;
                for (int flags : flagCandidates) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ctx != null) {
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
                                for (int k = 0; k < p.length; k++) {
                                    if (Context.class.isAssignableFrom(p[k])) invokeArgs[k] = ctx;
                                    else if (VirtualDisplayConfig.class.isAssignableFrom(p[k])) invokeArgs[k] = cfg;
                                    else if (p[k] == Handler.class) invokeArgs[k] = handler;
                                    else if (p[k] == Executor.class) invokeArgs[k] = inlineExec;
                                    else invokeArgs[k] = null;
                                }
                                Object res = m.invoke(dmg, invokeArgs);
                                if (res instanceof VirtualDisplay) {
                                    return (VirtualDisplay) res;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }

                    if (ctx != null) {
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
                                    invokeArgs[8] = null;
                                    invokeArgs[9] = p[9] == Executor.class ? inlineExec : handler;
                                    for (int k = 10; k < p.length; k++) {
                                        invokeArgs[k] = null;
                                    }
                                    Object res = m.invoke(dmg, invokeArgs);
                                    if (res instanceof VirtualDisplay) {
                                        return (VirtualDisplay) res;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }

            // Fallback via DisplayManager directly if available on API 33+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && baseCtx != null) {
                DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) {
                    for (int flags : flagCandidates) {
                        try {
                            VirtualDisplayConfig cfg = new VirtualDisplayConfig.Builder("AmusicHUD", width, height, dpi)
                                    .setFlags(flags)
                                    .setSurface(surface)
                                    .build();
                            VirtualDisplay vd = dm.createVirtualDisplay(cfg, handler, (VirtualDisplay.Callback) null);
                            if (vd != null) return vd;
                        } catch (Throwable ignored) {
                        }
                        try {
                            VirtualDisplay vd = dm.createVirtualDisplay(
                                    "AmusicHUD", width, height, dpi, surface, flags, (VirtualDisplay.Callback) null, handler
                            );
                            if (vd != null) return vd;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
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

    private static void cleanup() {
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
