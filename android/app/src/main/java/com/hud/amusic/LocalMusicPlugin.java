package com.hud.amusic;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.content.ContentUris;
import android.content.ContentValues;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

@CapacitorPlugin(name = "LocalMusic")
public class LocalMusicPlugin extends Plugin {
    private static volatile WeakReference<LocalMusicPlugin> sInstanceRef = null;

    public static void stopAllNativePlayback() {
        WeakReference<LocalMusicPlugin> ref = sInstanceRef;
        LocalMusicPlugin inst = ref != null ? ref.get() : null;
        if (inst != null) {
            try {
                inst.releaseNativePlayer();
            } catch (Throwable ignored) {
            }
        }
    }

    private static final String PREFS_NAME = "amusic_local_prefs";
    private static final String KEY_TREES = "tree_uris";
    private static final Set<String> AUDIO_EXTS = new HashSet<>();

    static {
        AUDIO_EXTS.add("mp3");
        AUDIO_EXTS.add("flac");
        AUDIO_EXTS.add("m4a");
        AUDIO_EXTS.add("aac");
        AUDIO_EXTS.add("ogg");
        AUDIO_EXTS.add("opus");
        AUDIO_EXTS.add("wav");
        AUDIO_EXTS.add("wma");
    }

    private ServerSocket serverSocket;
    private int serverPort = 0;
    private volatile boolean serverRunning = false;
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private final ExecutorService scanPool = Executors.newSingleThreadExecutor();

    private final Handler nativeHandler = new Handler(Looper.getMainLooper());
    private final Object nativePlayerLock = new Object();
    private MediaPlayer nativeFallbackPlayer;
    private volatile String nativeFallbackUri = "";
    private final Runnable nativeProgressTicker = new Runnable() {
        @Override
        public void run() {
            MediaPlayer mp;
            String curUri;
            synchronized (nativePlayerLock) {
                mp = nativeFallbackPlayer;
                curUri = nativeFallbackUri;
            }
            if (mp == null) return;
            try {
                boolean playing = mp.isPlaying();
                int pos = mp.getCurrentPosition();
                int dur = mp.getDuration();
                JSObject ev = new JSObject();
                ev.put("uri", curUri);
                ev.put("playing", playing);
                ev.put("positionMs", Math.max(0, pos));
                ev.put("durationMs", Math.max(0, dur));
                ev.put("ended", false);
                ev.put("error", false);
                notifyListeners("nativePlaybackState", ev);
                if (playing) {
                    nativeHandler.postDelayed(this, 450L);
                }
            } catch (Exception ignored) {
            }
        }
    };

    @Override
    public void load() {
        super.load();
        sInstanceRef = new WeakReference<>(this);
        startLocalHttpServer();
    }

    @Override
    protected void handleOnDestroy() {
        WeakReference<LocalMusicPlugin> ref = sInstanceRef;
        if (ref != null && ref.get() == this) {
            sInstanceRef = null;
        }
        releaseNativePlayer();
        serverRunning = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        ioPool.shutdownNow();
        scanPool.shutdownNow();
        super.handleOnDestroy();
    }

    private synchronized void startLocalHttpServer() {
        if (serverRunning && serverPort > 0 && serverSocket != null && !serverSocket.isClosed()) return;
        try {
            if (serverSocket != null) {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                }
            }
            serverSocket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
            serverPort = serverSocket.getLocalPort();
            serverRunning = true;
            Thread acceptThread = new Thread(() -> {
                while (serverRunning && serverSocket != null && !serverSocket.isClosed()) {
                    try {
                        Socket client = serverSocket.accept();
                        ioPool.execute(() -> handleHttpClient(client));
                    } catch (IOException ignored) {
                        if (!serverRunning) break;
                    }
                }
            }, "AmusicHttpServer");
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (IOException e) {
            serverRunning = false;
            serverPort = 0;
        }
    }

    private void handleHttpClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = s.getOutputStream();

            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.ROOT);
            String fullPath = parts[1];

            String rangeHeader = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    if ("range".equals(name)) {
                        rangeHeader = line.substring(colon + 1).trim();
                    }
                }
            }

            if ("OPTIONS".equals(method)) {
                byte[] hdr = ("HTTP/1.1 204 No Content\r\n" +
                        "Access-Control-Allow-Origin: *\r\n" +
                        "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                        "Access-Control-Allow-Headers: Range, Content-Type\r\n" +
                        "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, Content-Type\r\n" +
                        "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                out.write(hdr);
                out.flush();
                return;
            }

            if (fullPath.startsWith("/online-proxy")) {
                serveOnlineProxy(out, method, fullPath, rangeHeader);
                return;
            }

            String queryUri = extractQueryParam(fullPath, "uri");
            if (queryUri == null || queryUri.isEmpty()) {
                writeStatus(out, "400 Bad Request");
                return;
            }
            Uri contentUri = Uri.parse(queryUri);

            if (fullPath.startsWith("/cover")) {
                byte[] cover = extractCoverBytes(getContext(), contentUri);
                if (cover == null || cover.length == 0) {
                    writeStatus(out, "404 Not Found");
                    return;
                }
                String mime = detectImageMime(cover);
                String hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: " + mime + "\r\n" +
                        "Content-Length: " + cover.length + "\r\n" +
                        "Cache-Control: max-age=3600\r\n" +
                        "Access-Control-Allow-Origin: *\r\n" +
                        "Connection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                if (!"HEAD".equals(method)) {
                    out.write(cover);
                }
                out.flush();
                return;
            }

            if (fullPath.startsWith("/stream")) {
                serveAudioStream(out, method, contentUri, rangeHeader);
                return;
            }

            writeStatus(out, "404 Not Found");
        } catch (Exception ignored) {
        }
    }

    private void serveOnlineProxy(OutputStream out, String method, String fullPath, String rangeHeader) throws IOException {
        String rawUrl = extractQueryParam(fullPath, "url");
        if (rawUrl == null || (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://"))) {
            writeStatus(out, "400 Bad Request");
            return;
        }
        String customUa = extractQueryParam(fullPath, "ua");
        String ua = (customUa != null && !customUa.isEmpty())
                ? customUa
                : "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/125.0.0.0 Safari/537.36";

        java.net.HttpURLConnection conn = null;
        try {
            String curUrl = rawUrl;
            for (int hop = 0; hop < 6; hop++) {
                java.net.URL parsed = new java.net.URL(curUrl);
                String host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
                if (host.isEmpty() || "localhost".equals(host) || "127.0.0.1".equals(host)
                        || host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("169.254.")) {
                    writeStatus(out, "403 Forbidden");
                    return;
                }
                conn = (java.net.HttpURLConnection) parsed.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(20000);
                conn.setRequestMethod("HEAD".equals(method) ? "HEAD" : "GET");
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Encoding", "identity");
                if (host.contains("nct.vn") || host.contains("nhaccuatui")) {
                    conn.setRequestProperty("Referer", "https://www.nhaccuatui.com/");
                } else if (host.contains("zmdcdn") || host.contains("zingmp3")) {
                    conn.setRequestProperty("Referer", "https://zingmp3.vn/");
                } else if (host.contains("googlevideo.com") || host.contains("youtube.com") || host.contains("ytimg.com")) {
                    conn.setRequestProperty("Referer", "https://www.youtube.com/");
                    conn.setRequestProperty("Origin", "https://www.youtube.com");
                }
                if (rangeHeader != null && !rangeHeader.isEmpty()) {
                    conn.setRequestProperty("Range", rangeHeader);
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || loc.isEmpty()) {
                        writeStatus(out, "502 Bad Gateway");
                        return;
                    }
                    curUrl = new java.net.URL(parsed, loc).toString();
                    continue;
                }
                if (code < 200 || code >= 400) {
                    writeStatus(out, code == 403 ? "403 Forbidden" : (code == 404 ? "404 Not Found" : "502 Bad Gateway"));
                    return;
                }
                String ct = conn.getContentType();
                if (ct == null || ct.isEmpty() || ct.toLowerCase(Locale.ROOT).startsWith("text/html")) {
                    if (ct != null && ct.toLowerCase(Locale.ROOT).startsWith("text/html")) {
                        writeStatus(out, "502 Bad Gateway");
                        return;
                    }
                    ct = "audio/mpeg";
                }
                long contentLen = conn.getContentLengthLong();
                String contentRange = conn.getHeaderField("Content-Range");
                String statusStr = code == 206 ? "206 Partial Content" : "200 OK";
                StringBuilder hdr = new StringBuilder();
                hdr.append("HTTP/1.1 ").append(statusStr).append("\r\n");
                hdr.append("Content-Type: ").append(ct).append("\r\n");
                hdr.append("Accept-Ranges: bytes\r\n");
                if (contentLen >= 0) {
                    hdr.append("Content-Length: ").append(contentLen).append("\r\n");
                }
                if (contentRange != null && !contentRange.isEmpty()) {
                    hdr.append("Content-Range: ").append(contentRange).append("\r\n");
                }
                hdr.append("Access-Control-Allow-Origin: *\r\n");
                hdr.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, Content-Type\r\n");
                hdr.append("Connection: close\r\n\r\n");
                out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
                if (!"HEAD".equals(method)) {
                    try (InputStream is = conn.getInputStream()) {
                        byte[] buf = new byte[16384];
                        int r;
                        while ((r = is.read(buf)) != -1) {
                            out.write(buf, 0, r);
                        }
                    }
                }
                out.flush();
                return;
            }
            writeStatus(out, "508 Loop Detected");
        } catch (Exception e) {
            try {
                writeStatus(out, "502 Bad Gateway");
            } catch (IOException ignored) {
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String inferAudioMime(ContentResolver cr, Uri uri, String rawMime) {
        String name = "";
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = safeTrim(c.getString(idx));
            }
        } catch (Exception ignored) {
        }
        String target = (!name.isEmpty() ? name : String.valueOf(uri)).toLowerCase(Locale.ROOT);
        int qIdx = target.indexOf('?');
        if (qIdx > 0) target = target.substring(0, qIdx);
        if (target.endsWith(".mp3")) return "audio/mpeg";
        if (target.endsWith(".flac")) return "audio/flac";
        if (target.endsWith(".m4a") || target.endsWith(".mp4")) return "audio/mp4";
        if (target.endsWith(".ogg") || target.endsWith(".oga")) return "audio/ogg";
        if (target.endsWith(".opus")) return "audio/opus";
        if (target.endsWith(".wav")) return "audio/wav";
        if (target.endsWith(".aac")) return "audio/aac";
        if (target.endsWith(".wma")) return "audio/x-ms-wma";

        String m = rawMime == null ? "" : rawMime.trim().toLowerCase(Locale.ROOT);
        if ("audio/x-flac".equals(m)) return "audio/flac";
        if ("audio/mp4a-latm".equals(m) || "audio/m4a".equals(m) || "audio/x-m4a".equals(m)) return "audio/mp4";
        if ("audio/mpeg3".equals(m) || "audio/mp3".equals(m) || "audio/x-mpeg-3".equals(m)) return "audio/mpeg";
        if ("audio/x-wav".equals(m)) return "audio/wav";
        if (m.startsWith("audio/") && !m.equals("audio/octet-stream") && !m.equals("audio/*")) {
            return m;
        }
        return "audio/mpeg";
    }

    private static class StreamSniffResult {
        long baseOffset = 0L;
        String mimeOverride = null;
    }

    private static String sniffContainerMime(byte[] b, int off, int len) {
        if (len - off >= 8 && b[off + 4] == 'f' && b[off + 5] == 't' && b[off + 6] == 'y' && b[off + 7] == 'p') {
            return "audio/mp4";
        }
        if (len - off >= 4 && b[off] == 'f' && b[off + 1] == 'L' && b[off + 2] == 'a' && b[off + 3] == 'C') {
            return "audio/flac";
        }
        if (len - off >= 4 && b[off] == 'O' && b[off + 1] == 'g' && b[off + 2] == 'g' && b[off + 3] == 'S') {
            return "audio/ogg";
        }
        if (len - off >= 4 && b[off] == 'R' && b[off + 1] == 'I' && b[off + 2] == 'F' && b[off + 3] == 'F') {
            return "audio/wav";
        }
        if (len - off >= 4 && (b[off] & 0xFF) == 0x1A && (b[off + 1] & 0xFF) == 0x45 && (b[off + 2] & 0xFF) == 0xDF && (b[off + 3] & 0xFF) == 0xA3) {
            return "audio/webm";
        }
        if (len - off >= 4 && (b[off] & 0xFF) == 0x30 && (b[off + 1] & 0xFF) == 0x26 && (b[off + 2] & 0xFF) == 0xB2 && (b[off + 3] & 0xFF) == 0x75) {
            return "audio/x-ms-wma";
        }
        if (len - off >= 2 && (b[off] & 0xFF) == 0xFF && (b[off + 1] & 0xF6) == 0xF0) {
            return "audio/aac";
        }
        return null;
    }

    private static StreamSniffResult inspectStreamStart(ContentResolver cr, Uri uri, long totalLen) {
        StreamSniffResult res = new StreamSniffResult();
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) return res;
            byte[] hdr = new byte[16];
            long pos = 0L;
            int id3Hops = 0;
            while (id3Hops < 6) {
                int r = readUpTo(is, hdr, 0, 12);
                if (r < 4) return res;
                if (r >= 10 && hdr[0] == 'I' && hdr[1] == 'D' && hdr[2] == '3'
                        && (hdr[3] & 0xFF) <= 4
                        && ((hdr[6] | hdr[7] | hdr[8] | hdr[9]) & 0x80) == 0) {
                    int tagSize = readSynchsafe(hdr, 6);
                    int footerSize = ((hdr[3] & 0xFF) == 4 && (hdr[5] & 0x10) != 0) ? 10 : 0;
                    long skipBytes = Math.max(0L, 10L + tagSize + footerSize - r);
                    if (totalLen > 0 && pos + r + skipBytes >= totalLen) return res;
                    skipFully(is, skipBytes);
                    pos += r + skipBytes;
                    id3Hops++;
                } else {
                    String m = sniffContainerMime(hdr, 0, r);
                    if (m != null) {
                        res.mimeOverride = m;
                        if (pos > 0 && !"audio/aac".equals(m)) {
                            // Unwrap accidental ID3 wrapper placed in front of non-MP3 containers (M4A/FLAC/OGG/WAV/WebM)
                            res.baseOffset = pos;
                        }
                    }
                    return res;
                }
            }
        } catch (Exception ignored) {
        }
        return res;
    }

    private void serveAudioStream(OutputStream out, String method, Uri uri, String rangeHeader) throws IOException {
        ContentResolver cr = getContext().getContentResolver();
        long totalLen = -1L;
        // Prefer fstat() on the open descriptor because MediaProvider OpenableColumns.SIZE can be stale right after tag edits
        try (ParcelFileDescriptor statPfd = cr.openFileDescriptor(uri, "r")) {
            if (statPfd != null && statPfd.getStatSize() > 0) {
                totalLen = statPfd.getStatSize();
            }
        } catch (Exception ignored) {
        }
        if (totalLen <= 0) {
            totalLen = querySize(cr, uri);
        }
        String mime = inferAudioMime(cr, uri, cr.getType(uri));

        boolean hasRange = rangeHeader != null && rangeHeader.toLowerCase(Locale.ROOT).startsWith("bytes=");
        if (totalLen <= 0) {
            byte[] allBytes = readAllBytes(cr, uri);
            if (allBytes == null) {
                writeStatus(out, "404 Not Found");
                return;
            }
            int skipOff = 0;
            StreamSniffResult sniff = inspectStreamStart(cr, uri, allBytes.length);
            if (sniff.mimeOverride != null) mime = sniff.mimeOverride;
            if (sniff.baseOffset > 0 && sniff.baseOffset < allBytes.length) {
                skipOff = (int) sniff.baseOffset;
            }
            totalLen = allBytes.length - skipOff;
            long[] range = parseRange(hasRange ? rangeHeader : null, totalLen);
            long start = range[0];
            long end = range[1];
            long len = Math.max(0, end - start + 1);
            String status = hasRange ? "206 Partial Content" : "200 OK";
            StringBuilder hdr = new StringBuilder();
            hdr.append("HTTP/1.1 ").append(status).append("\r\n");
            hdr.append("Content-Type: ").append(mime).append("\r\n");
            hdr.append("Accept-Ranges: bytes\r\n");
            hdr.append("Cache-Control: no-store\r\n");
            hdr.append("Content-Length: ").append(len).append("\r\n");
            if (hasRange) {
                hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(totalLen).append("\r\n");
            }
            hdr.append("Access-Control-Allow-Origin: *\r\n");
            hdr.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, Content-Type\r\n");
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            if (!"HEAD".equals(method) && len > 0) {
                out.write(allBytes, skipOff + (int) start, (int) len);
            }
            out.flush();
            return;
        }

        StreamSniffResult sniff = inspectStreamStart(cr, uri, totalLen);
        if (sniff.mimeOverride != null) mime = sniff.mimeOverride;
        long baseOffset = (sniff.baseOffset > 0 && sniff.baseOffset < totalLen) ? sniff.baseOffset : 0L;
        long effectiveTotalLen = totalLen - baseOffset;

        long[] range = parseRange(hasRange ? rangeHeader : null, effectiveTotalLen);
        long start = range[0];
        long end = range[1];
        long len = Math.max(0, end - start + 1);
        long fileStart = baseOffset + start;
        String status = hasRange ? "206 Partial Content" : "200 OK";

        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(status).append("\r\n");
        hdr.append("Content-Type: ").append(mime).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Cache-Control: no-store\r\n");
        hdr.append("Content-Length: ").append(len).append("\r\n");
        if (hasRange) {
            hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(effectiveTotalLen).append("\r\n");
        }
        hdr.append("Access-Control-Allow-Origin: *\r\n");
        hdr.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, Content-Type\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));

        if (!"HEAD".equals(method)) {
            boolean servedViaPfd = false;
            try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r")) {
                if (pfd != null) {
                    try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                        FileChannel ch = fis.getChannel();
                        if (fileStart > 0) ch.position(fileStart);
                        byte[] buf = new byte[32768];
                        ByteBuffer bb = ByteBuffer.wrap(buf);
                        long remaining = len;
                        while (remaining > 0) {
                            bb.clear();
                            bb.limit((int) Math.min(buf.length, remaining));
                            int read = ch.read(bb);
                            if (read <= 0) break;
                            out.write(buf, 0, read);
                            remaining -= read;
                        }
                        servedViaPfd = true;
                    }
                }
            } catch (Exception ignored) {
            }

            if (!servedViaPfd) {
                try (InputStream is = cr.openInputStream(uri)) {
                    if (is != null) {
                        long toSkip = fileStart;
                        byte[] skipBuf = new byte[8192];
                        while (toSkip > 0) {
                            int r = is.read(skipBuf, 0, (int) Math.min(skipBuf.length, toSkip));
                            if (r == -1) break;
                            toSkip -= r;
                        }
                        byte[] buf = new byte[32768];
                        long remaining = len;
                        while (remaining > 0) {
                            int read = is.read(buf, 0, (int) Math.min(buf.length, remaining));
                            if (read == -1) break;
                            out.write(buf, 0, read);
                            remaining -= read;
                        }
                    }
                }
            }
        }
        out.flush();
    }

    private static long[] parseRange(String rangeHeader, long totalLen) {
        long start = 0;
        long end = Math.max(0, totalLen - 1);
        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
            String spec = rangeHeader.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma > 0) spec = spec.substring(0, comma);
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String sStart = spec.substring(0, dash).trim();
                String sEnd = spec.substring(dash + 1).trim();
                try {
                    if (!sStart.isEmpty()) {
                        start = Long.parseLong(sStart);
                        if (!sEnd.isEmpty()) end = Math.min(totalLen - 1, Long.parseLong(sEnd));
                    } else if (!sEnd.isEmpty()) {
                        long suffix = Long.parseLong(sEnd);
                        start = Math.max(0, totalLen - suffix);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (start > end) start = Math.max(0, end);
        return new long[]{start, end};
    }

    private static void writeStatus(OutputStream out, String status) throws IOException {
        String hdr = "HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static String extractQueryParam(String fullPath, String key) {
        int q = fullPath.indexOf('?');
        if (q < 0) return null;
        String query = fullPath.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static long querySize(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    private static byte[] readAllBytes(ContentResolver cr, Uri uri) {
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = is.read(buf)) != -1) {
                bos.write(buf, 0, r);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] extractCoverBytes(Context ctx, Uri uri) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(ctx, uri);
            return mmr.getEmbeddedPicture();
        } catch (Exception ignored) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static String detectImageMime(byte[] bytes) {
        if (bytes.length >= 4 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50) return "image/png";
        if (bytes.length >= 4 && bytes[0] == 0x52 && bytes[1] == 0x49) return "image/webp";
        return "image/jpeg";
    }

    @PluginMethod
    public void getServerUrl(PluginCall call) {
        startLocalHttpServer();
        JSObject ret = new JSObject();
        ret.put("url", serverPort > 0 ? "http://127.0.0.1:" + serverPort : "");
        call.resolve(ret);
    }

    @PluginMethod
    public void pickFolder(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(call, intent, "onFolderPicked");
    }

    @ActivityCallback
    private void onFolderPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
            call.reject("CANCELLED");
            return;
        }
        Uri treeUri = result.getData().getData();
        if (treeUri == null) {
            call.reject("NO_URI");
            return;
        }

        int takeFlags = result.getData().getFlags()
                & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if ((takeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) {
            takeFlags |= Intent.FLAG_GRANT_READ_URI_PERMISSION;
        }
        try {
            getContext().getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
        } catch (Exception ignored) {
        }

        saveTreeUri(treeUri.toString());

        scanPool.execute(() -> {
            try {
                startLocalHttpServer();
                JSArray songs = scanTree(treeUri);
                JSObject ret = new JSObject();
                ret.put("treeUri", treeUri.toString());
                ret.put("folderName", getTreeDisplayName(treeUri));
                ret.put("serverUrl", serverPort > 0 ? "http://127.0.0.1:" + serverPort : "");
                ret.put("songs", songs);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("SCAN_FAILED: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void rescanFolders(PluginCall call) {
        scanPool.execute(() -> {
            try {
                startLocalHttpServer();
                List<String> trees = loadTreeUris();
                JSArray allSongs = new JSArray();
                JSArray folderNames = new JSArray();
                for (String uStr : trees) {
                    Uri treeUri = Uri.parse(uStr);
                    folderNames.put(getTreeDisplayName(treeUri));
                    JSArray items = scanTree(treeUri);
                    for (int i = 0; i < items.length(); i++) {
                        allSongs.put(items.getJSONObject(i));
                    }
                }
                JSObject ret = new JSObject();
                ret.put("serverUrl", serverPort > 0 ? "http://127.0.0.1:" + serverPort : "");
                ret.put("folders", folderNames);
                ret.put("songs", allSongs);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("RESCAN_FAILED: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void readTrackBase64(PluginCall call) {
        String uriStr = call.getString("uri");
        if (uriStr == null || uriStr.isEmpty()) {
            call.reject("MISSING_URI");
            return;
        }
        ioPool.execute(() -> {
            byte[] bytes = readAllBytes(getContext().getContentResolver(), Uri.parse(uriStr));
            if (bytes == null) {
                call.reject("READ_FAILED");
                return;
            }
            JSObject ret = new JSObject();
            ret.put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP));
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void writeTrackBase64(PluginCall call) {
        String uriStr = call.getString("uri");
        String b64 = call.getString("base64");
        if (uriStr == null || b64 == null) {
            call.reject("MISSING_ARGS");
            return;
        }
        ioPool.execute(() -> {
            try {
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                Uri trackUri = Uri.parse(uriStr);
                ContentResolver cr = getContext().getContentResolver();
                boolean wrote = false;

                try (ParcelFileDescriptor pfd = cr.openFileDescriptor(trackUri, "rw")) {
                    if (pfd != null) {
                        try (FileOutputStream fos = new FileOutputStream(pfd.getFileDescriptor())) {
                            FileChannel ch = fos.getChannel();
                            ch.position(0);
                            ch.truncate(0);
                            ByteBuffer bb = ByteBuffer.wrap(bytes);
                            while (bb.hasRemaining()) {
                                ch.write(bb);
                            }
                            fos.flush();
                            try {
                                pfd.getFileDescriptor().sync();
                            } catch (Exception ignored) {
                            }
                            wrote = true;
                        }
                    }
                } catch (Exception ignored) {
                }

                if (!wrote) {
                    OutputStream os = null;
                    try {
                        for (String mode : new String[]{"rwt", "wt", "w"}) {
                            try {
                                os = cr.openOutputStream(trackUri, mode);
                                if (os != null) break;
                            } catch (Exception ignored) {
                            }
                        }
                        if (os == null) {
                            call.reject("OPEN_OUTPUT_FAILED");
                            return;
                        }
                        os.write(bytes);
                        os.flush();
                    } finally {
                        if (os != null) {
                            try {
                                os.close();
                            } catch (IOException ignored) {
                            }
                        }
                    }
                }
                call.resolve();
            } catch (Exception e) {
                call.reject("WRITE_FAILED: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void removeFolderTree(PluginCall call) {
        String rawPath = safeTrim(call.getString("path"));
        boolean clearAll = Boolean.TRUE.equals(call.getBoolean("clearAll", false));
        JSArray remainingArr = call.getArray("remainingPaths");
        List<String> remainingPaths = new ArrayList<>();
        if (remainingArr != null) {
            for (int i = 0; i < remainingArr.length(); i++) {
                String p = safeTrim(remainingArr.optString(i, ""));
                if (!p.isEmpty()) remainingPaths.add(p);
            }
        }
        String normTarget = rawPath.endsWith("/") && rawPath.length() > 1
                ? rawPath.substring(0, rawPath.length() - 1)
                : rawPath;

        List<String> trees = loadTreeUris();
        Set<String> kept = new LinkedHashSet<>();
        int removed = 0;
        ContentResolver cr = getContext().getContentResolver();
        for (String uStr : trees) {
            if (clearAll) {
                removed++;
                try {
                    cr.releasePersistableUriPermission(
                            Uri.parse(uStr),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    );
                } catch (Exception ignored) {
                }
                continue;
            }
            String label = getTreeDisplayName(Uri.parse(uStr));
            String treePrefix = label.startsWith("/") ? label : "/" + label;
            if (treePrefix.endsWith("/") && treePrefix.length() > 1) {
                treePrefix = treePrefix.substring(0, treePrefix.length() - 1);
            }
            boolean exactMatch = !normTarget.isEmpty() && treePrefix.equals(normTarget);
            boolean hasAnyRemaining = true;
            if (remainingArr != null) {
                hasAnyRemaining = false;
                for (String rp : remainingPaths) {
                    if (rp.equals(treePrefix) || rp.startsWith(treePrefix + "/")) {
                        hasAnyRemaining = true;
                        break;
                    }
                }
            }
            if (exactMatch || !hasAnyRemaining) {
                removed++;
                try {
                    cr.releasePersistableUriPermission(
                            Uri.parse(uStr),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    );
                } catch (Exception ignored) {
                }
            } else {
                kept.add(uStr);
            }
        }
        getPrefs().edit().putStringSet(KEY_TREES, kept).apply();
        JSObject ret = new JSObject();
        ret.put("removed", removed);
        ret.put("remaining", kept.size());
        call.resolve(ret);
    }

    private void releaseNativePlayer() {
        nativeHandler.removeCallbacks(nativeProgressTicker);
        synchronized (nativePlayerLock) {
            nativeFallbackUri = "";
            if (nativeFallbackPlayer != null) {
                try {
                    nativeFallbackPlayer.stop();
                } catch (Exception ignored) {
                }
                try {
                    nativeFallbackPlayer.reset();
                } catch (Exception ignored) {
                }
                try {
                    nativeFallbackPlayer.release();
                } catch (Exception ignored) {
                }
                nativeFallbackPlayer = null;
            }
        }
    }

    @PluginMethod
    public void nativePlay(PluginCall call) {
        String uriStr = safeTrim(call.getString("uri"));
        int startPosMs = call.getInt("posMs", 0);
        if (uriStr.isEmpty()) {
            call.reject("MISSING_URI");
            return;
        }
        nativeHandler.post(() -> {
            releaseNativePlayer();
            Context ctx = getContext();
            ContentResolver cr = ctx.getContentResolver();
            Uri trackUri = Uri.parse(uriStr);
            MediaPlayer mp = new MediaPlayer();
            try {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build());
                try {
                    mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
                } catch (Exception ignored) {
                }
                boolean dataSourceSet = false;
                try (ParcelFileDescriptor pfd = cr.openFileDescriptor(trackUri, "r")) {
                    if (pfd != null) {
                        mp.setDataSource(pfd.getFileDescriptor());
                        dataSourceSet = true;
                    }
                } catch (Exception ignored) {
                }
                if (!dataSourceSet) {
                    mp.setDataSource(ctx, trackUri);
                }

                synchronized (nativePlayerLock) {
                    nativeFallbackPlayer = mp;
                    nativeFallbackUri = uriStr;
                }

                mp.setOnPreparedListener(player -> {
                    synchronized (nativePlayerLock) {
                        if (nativeFallbackPlayer != player) return;
                    }
                    try {
                        if (startPosMs > 0) {
                            player.seekTo(startPosMs);
                        }
                        player.start();
                        int dur = Math.max(0, player.getDuration());
                        int pos = Math.max(0, player.getCurrentPosition());
                        JSObject ev = new JSObject();
                        ev.put("uri", uriStr);
                        ev.put("playing", true);
                        ev.put("positionMs", pos);
                        ev.put("durationMs", dur);
                        ev.put("ended", false);
                        ev.put("error", false);
                        notifyListeners("nativePlaybackState", ev);
                        nativeHandler.removeCallbacks(nativeProgressTicker);
                        nativeHandler.postDelayed(nativeProgressTicker, 450L);
                    } catch (Exception e) {
                        JSObject errEv = new JSObject();
                        errEv.put("uri", uriStr);
                        errEv.put("playing", false);
                        errEv.put("positionMs", 0);
                        errEv.put("durationMs", 0);
                        errEv.put("ended", false);
                        errEv.put("error", true);
                        notifyListeners("nativePlaybackState", errEv);
                        releaseNativePlayer();
                    }
                });
                mp.setOnCompletionListener(player -> {
                    synchronized (nativePlayerLock) {
                        if (nativeFallbackPlayer != player) return;
                    }
                    nativeHandler.removeCallbacks(nativeProgressTicker);
                    int dur = 0;
                    try {
                        dur = Math.max(0, player.getDuration());
                    } catch (Exception ignored) {
                    }
                    JSObject ev = new JSObject();
                    ev.put("uri", uriStr);
                    ev.put("playing", false);
                    ev.put("positionMs", dur);
                    ev.put("durationMs", dur);
                    ev.put("ended", true);
                    ev.put("error", false);
                    notifyListeners("nativePlaybackState", ev);
                });
                mp.setOnErrorListener((player, what, extra) -> {
                    synchronized (nativePlayerLock) {
                        if (nativeFallbackPlayer != player) return true;
                    }
                    nativeHandler.removeCallbacks(nativeProgressTicker);
                    JSObject ev = new JSObject();
                    ev.put("uri", uriStr);
                    ev.put("playing", false);
                    ev.put("positionMs", 0);
                    ev.put("durationMs", 0);
                    ev.put("ended", false);
                    ev.put("error", true);
                    notifyListeners("nativePlaybackState", ev);
                    releaseNativePlayer();
                    return true;
                });
                mp.prepareAsync();
                call.resolve();
            } catch (Exception e) {
                try {
                    mp.release();
                } catch (Exception ignored) {
                }
                releaseNativePlayer();
                call.reject("NATIVE_PLAY_FAILED: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void nativePause(PluginCall call) {
        nativeHandler.removeCallbacks(nativeProgressTicker);
        synchronized (nativePlayerLock) {
            if (nativeFallbackPlayer != null) {
                try {
                    if (nativeFallbackPlayer.isPlaying()) {
                        nativeFallbackPlayer.pause();
                    }
                    JSObject ev = new JSObject();
                    ev.put("uri", nativeFallbackUri);
                    ev.put("playing", false);
                    ev.put("positionMs", Math.max(0, nativeFallbackPlayer.getCurrentPosition()));
                    ev.put("durationMs", Math.max(0, nativeFallbackPlayer.getDuration()));
                    ev.put("ended", false);
                    ev.put("error", false);
                    notifyListeners("nativePlaybackState", ev);
                } catch (Exception ignored) {
                }
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void nativeResume(PluginCall call) {
        synchronized (nativePlayerLock) {
            if (nativeFallbackPlayer != null) {
                try {
                    nativeFallbackPlayer.start();
                    JSObject ev = new JSObject();
                    ev.put("uri", nativeFallbackUri);
                    ev.put("playing", true);
                    ev.put("positionMs", Math.max(0, nativeFallbackPlayer.getCurrentPosition()));
                    ev.put("durationMs", Math.max(0, nativeFallbackPlayer.getDuration()));
                    ev.put("ended", false);
                    ev.put("error", false);
                    notifyListeners("nativePlaybackState", ev);
                    nativeHandler.removeCallbacks(nativeProgressTicker);
                    nativeHandler.postDelayed(nativeProgressTicker, 450L);
                } catch (Exception ignored) {
                }
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void nativeSeek(PluginCall call) {
        int posMs = call.getInt("posMs", 0);
        synchronized (nativePlayerLock) {
            if (nativeFallbackPlayer != null) {
                try {
                    int safePos = Math.max(0, posMs);
                    nativeFallbackPlayer.seekTo(safePos);
                    JSObject ev = new JSObject();
                    ev.put("uri", nativeFallbackUri);
                    ev.put("playing", nativeFallbackPlayer.isPlaying());
                    ev.put("positionMs", safePos);
                    ev.put("durationMs", Math.max(0, nativeFallbackPlayer.getDuration()));
                    ev.put("ended", false);
                    ev.put("error", false);
                    notifyListeners("nativePlaybackState", ev);
                } catch (Exception ignored) {
                }
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void nativeStop(PluginCall call) {
        releaseNativePlayer();
        call.resolve();
    }

    @PluginMethod
    public void readClipboard(PluginCall call) {
        AtomicReference<String> ref = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                Context ctx = getActivity() != null ? getActivity() : getContext();
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData clip = cm.getPrimaryClip();
                    if (clip != null && clip.getItemCount() > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < clip.getItemCount(); i++) {
                            CharSequence cs = clip.getItemAt(i).coerceToText(ctx);
                            if (cs != null && cs.length() > 0) {
                                if (sb.length() > 0) sb.append('\n');
                                sb.append(cs);
                            }
                        }
                        ref.set(sb.toString());
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(900, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        JSObject ret = new JSObject();
        ret.put("text", ref.get());
        call.resolve(ret);
    }

    @PluginMethod
    public void renameTrack(PluginCall call) {
        String uriStr = call.getString("uri");
        String newNameRaw = call.getString("newName");
        if (uriStr == null || uriStr.isEmpty() || newNameRaw == null || newNameRaw.trim().isEmpty()) {
            call.reject("MISSING_ARGS");
            return;
        }
        ioPool.execute(() -> {
            try {
                Context ctx = getContext();
                ContentResolver cr = ctx.getContentResolver();
                Uri trackUri = Uri.parse(uriStr);
                String safeName = newNameRaw.trim()
                        .replaceAll("[\\\\/:*?\"<>|]", "_")
                        .replaceAll("\\s+", " ")
                        .trim();
                if (safeName.isEmpty()) {
                    call.reject("INVALID_NAME");
                    return;
                }

                String currentName = "";
                try (Cursor c = cr.query(trackUri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0) currentName = safeTrim(c.getString(idx));
                    }
                } catch (Exception ignored) {
                }
                if (currentName.equals(safeName)) {
                    JSObject ret = new JSObject();
                    ret.put("uri", uriStr);
                    ret.put("name", safeName);
                    ret.put("renamed", true);
                    call.resolve(ret);
                    return;
                }

                if (DocumentsContract.isDocumentUri(ctx, trackUri)) {
                    Uri renamedUri = DocumentsContract.renameDocument(cr, trackUri, safeName);
                    if (renamedUri != null) {
                        JSObject ret = new JSObject();
                        ret.put("uri", renamedUri.toString());
                        ret.put("name", safeName);
                        ret.put("renamed", true);
                        call.resolve(ret);
                        return;
                    }
                } else if ("file".equalsIgnoreCase(trackUri.getScheme()) && trackUri.getPath() != null) {
                    File src = new File(trackUri.getPath());
                    File dst = new File(src.getParentFile(), safeName);
                    if (src.exists() && (!dst.exists() || src.equals(dst)) && src.renameTo(dst)) {
                        JSObject ret = new JSObject();
                        ret.put("uri", Uri.fromFile(dst).toString());
                        ret.put("name", safeName);
                        ret.put("renamed", true);
                        call.resolve(ret);
                        return;
                    }
                } else if ("content".equalsIgnoreCase(trackUri.getScheme())) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                    int updated = cr.update(trackUri, cv, null, null);
                    if (updated > 0) {
                        JSObject ret = new JSObject();
                        ret.put("uri", uriStr);
                        ret.put("name", safeName);
                        ret.put("renamed", true);
                        call.resolve(ret);
                        return;
                    }
                }

                JSObject ret = new JSObject();
                ret.put("uri", uriStr);
                ret.put("name", currentName.isEmpty() ? safeName : currentName);
                ret.put("renamed", false);
                call.resolve(ret);
            } catch (Exception e) {
                JSObject ret = new JSObject();
                ret.put("uri", uriStr);
                ret.put("name", newNameRaw.trim());
                ret.put("renamed", false);
                call.resolve(ret);
            }
        });
    }

    @PluginMethod
    public void inspectTracks(PluginCall call) {
        JSArray tracks = call.getArray("tracks");
        if (tracks == null) {
            call.reject("MISSING_TRACKS");
            return;
        }
        ioPool.execute(() -> {
            MediaMetadataRetriever mmr = null;
            try {
                ContentResolver cr = getContext().getContentResolver();
                Context ctx = getContext();
                Map<String, Uri> treeLrcByBaseName = null;
                JSArray results = new JSArray();
                for (int i = 0; i < tracks.length(); i++) {
                    try {
                        JSONObject item = tracks.optJSONObject(i);
                        if (item == null) continue;
                        String uriStr = item.optString("uri", "");
                        String name = item.optString("name", "");
                        if (uriStr.isEmpty()) continue;

                        Uri trackUri = Uri.parse(uriStr);
                        HeaderTagMeta meta = inspectHeaderTags(cr, trackUri, name);

                        // Fall back to Android MediaMetadataRetriever if cover or basic tags were missed
                        if (!meta.hasCover || meta.title.isEmpty() || isDirtyText(meta.title)
                                || meta.artist.isEmpty() || isDirtyText(meta.artist)
                                || meta.album.isEmpty() || isDirtyText(meta.album)) {
                            try {
                                if (mmr == null) mmr = new MediaMetadataRetriever();
                                mmr.setDataSource(ctx, trackUri);
                                if (!meta.hasCover) {
                                    byte[] pic = mmr.getEmbeddedPicture();
                                    if (pic != null && pic.length > 0) {
                                        meta.hasCover = true;
                                    }
                                }
                                if (meta.title.isEmpty() || isDirtyText(meta.title)) {
                                    String t = recoverMojibake(safeTrim(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)));
                                    if (!t.isEmpty() && !isDirtyText(t)) meta.title = t;
                                }
                                if (meta.artist.isEmpty() || isDirtyText(meta.artist)) {
                                    String a = recoverMojibake(safeTrim(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)));
                                    if (!a.isEmpty() && !"<unknown>".equalsIgnoreCase(a) && !isDirtyText(a)) meta.artist = a;
                                }
                                if (meta.album.isEmpty() || isDirtyText(meta.album)) {
                                    String b = recoverMojibake(safeTrim(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)));
                                    if (!b.isEmpty() && !"<unknown>".equalsIgnoreCase(b) && !isDirtyText(b)) meta.album = b;
                                }
                            } catch (Exception ignored) {
                                if (mmr != null) {
                                    try {
                                        mmr.release();
                                    } catch (Exception ignored2) {
                                    }
                                    mmr = null;
                                }
                            }
                        }

                        if (isDirtyText(meta.title) || isDirtyText(meta.artist)) {
                            String stem = baseNameRaw(name);
                            int sep = stem.indexOf(" - ");
                            if (sep > 0) {
                                String fnTitle = stem.substring(0, sep).trim();
                                String fnArtist = stem.substring(sep + 3).trim();
                                if (isDirtyText(meta.title) && !fnTitle.isEmpty()) meta.title = fnTitle;
                                if (isDirtyText(meta.artist) && !fnArtist.isEmpty()) meta.artist = fnArtist;
                            } else if (isDirtyText(meta.title) && !stem.isEmpty()) {
                                meta.title = stem;
                            }
                        }
                        if (isDirtyText(meta.album)) meta.album = "";

                        // Check sibling / tree sidecar .lrc if embedded lyrics are absent or unsynced
                        if (meta.lyrics.isEmpty() || !LRC_SYNC_RE.matcher(meta.lyrics).find()) {
                            String sidecar = findSiblingLrcText(ctx, cr, trackUri, name);
                            if (sidecar.isEmpty()) {
                                if (treeLrcByBaseName == null) {
                                    treeLrcByBaseName = collectTreeLrcMap(cr);
                                }
                                String baseKey = baseNameLower(name);
                                Uri matchedLrc = treeLrcByBaseName.get(baseKey);
                                if (matchedLrc != null) {
                                    sidecar = readSmallText(cr, matchedLrc);
                                }
                            }
                            if (!sidecar.isEmpty()) {
                                meta.lyrics = pickBetterLyrics(meta.lyrics, sidecar);
                            }
                        }

                        JSObject row = new JSObject();
                        row.put("uri", uriStr);
                        row.put("title", meta.title);
                        row.put("artist", meta.artist);
                        row.put("album", meta.album);
                        row.put("hasCover", meta.hasCover);
                        row.put("lyrics", meta.lyrics);
                        results.put(row);
                    } catch (Throwable ignored) {
                    }
                }
                JSObject ret = new JSObject();
                ret.put("results", results);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("INSPECT_FAILED: " + e.getMessage());
            } finally {
                if (mmr != null) {
                    try {
                        mmr.release();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private SharedPreferences getPrefs() {
        return getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void saveTreeUri(String uri) {
        Set<String> existing = new LinkedHashSet<>(getPrefs().getStringSet(KEY_TREES, new HashSet<>()));
        existing.add(uri);
        getPrefs().edit().putStringSet(KEY_TREES, existing).apply();
    }

    private List<String> loadTreeUris() {
        return new ArrayList<>(getPrefs().getStringSet(KEY_TREES, new HashSet<>()));
    }

    private String getTreeDisplayName(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            int colon = docId.indexOf(':');
            String rel = colon >= 0 ? docId.substring(colon + 1) : docId;
            if (rel.isEmpty()) return "Bộ nhớ thiết bị";
            return rel;
        } catch (Exception e) {
            return "Thư mục nhạc";
        }
    }

    private JSArray scanTree(Uri treeUri) {
        ContentResolver cr = getContext().getContentResolver();
        String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        String rootLabel = getTreeDisplayName(treeUri);
        String rootPrefix = rootLabel.startsWith("/") ? rootLabel : "/" + rootLabel;
        if (rootPrefix.endsWith("/")) rootPrefix = rootPrefix.substring(0, rootPrefix.length() - 1);

        Map<String, MediaMeta> msByNameSize = new HashMap<>();
        Map<String, MediaMeta> msByName = new HashMap<>();
        loadMediaStoreCache(cr, msByNameSize, msByName);

        ArrayDeque<String[]> queue = new ArrayDeque<>();
        queue.add(new String[]{rootDocId, rootPrefix});

        List<ScannedAudio> audios = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();
        Map<String, Uri> lrcs = new HashMap<>();

        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE
        };

        while (!queue.isEmpty()) {
            String[] dir = queue.poll();
            String dirId = dir[0];
            String dirPath = dir[1];
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId);

            try (Cursor c = cr.query(childrenUri, projection, null, null, null)) {
                if (c == null) continue;
                int idxId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int idxName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int idxMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int idxMod = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                int idxSize = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);

                while (c.moveToNext()) {
                    String docId = idxId >= 0 ? c.getString(idxId) : null;
                    String name = idxName >= 0 ? c.getString(idxName) : null;
                    String mime = idxMime >= 0 ? c.getString(idxMime) : "";
                    long mtime = idxMod >= 0 ? c.getLong(idxMod) : 0L;
                    long size = (idxSize >= 0 && !c.isNull(idxSize)) ? c.getLong(idxSize) : -1L;
                    if (docId == null || name == null || name.startsWith(".")) continue;

                    String fullPath = dirPath + "/" + name;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        queue.add(new String[]{docId, fullPath});
                        continue;
                    }

                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    String lower = name.toLowerCase(Locale.ROOT);
                    int dot = lower.lastIndexOf('.');
                    String ext = dot >= 0 ? lower.substring(dot + 1) : "";

                    if ("lrc".equals(ext)) {
                        String base = fullPath.substring(0, fullPath.length() - 4).toLowerCase(Locale.ROOT);
                        lrcs.put(base, docUri);
                    } else if (AUDIO_EXTS.contains(ext) || (mime != null && mime.startsWith("audio/"))) {
                        if (seenPaths.add(fullPath)) {
                            audios.add(new ScannedAudio(docUri, name, fullPath, mtime, size));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        JSArray out = new JSArray();
        MediaMetadataRetriever mmr = null;
        int total = audios.size();
        try {
            for (int i = 0; i < total; i++) {
                ScannedAudio item = audios.get(i);
                String lowerName = item.name.toLowerCase(Locale.ROOT);
                MediaMeta cached = item.size > 0
                        ? msByNameSize.get(lowerName + "_" + item.size)
                        : null;
                if (cached == null) cached = msByName.get(lowerName);

                HeaderTagMeta tagMeta = inspectHeaderTags(cr, item.uri, item.name);
                String title = tagMeta.title;
                String artist = tagMeta.artist;
                String album = tagMeta.album;
                long durationMs = cached != null ? cached.durationMs : 0L;

                if (cached != null) {
                    if ((title.isEmpty() || isDirtyText(title)) && !isDirtyText(cached.title)) {
                        title = cached.title;
                    }
                    if ((artist.isEmpty() || isDirtyText(artist)) && !isDirtyText(cached.artist)) {
                        artist = cached.artist;
                    }
                    if ((album.isEmpty() || isDirtyText(album)) && !isDirtyText(cached.album)) {
                        album = cached.album;
                    }
                }

                boolean needMmr = !tagMeta.hasCover
                        || title.isEmpty() || isDirtyText(title)
                        || artist.isEmpty() || isDirtyText(artist)
                        || durationMs == 0L;
                if (needMmr) {
                    try {
                        if (mmr == null) mmr = new MediaMetadataRetriever();
                        mmr.setDataSource(getContext(), item.uri);
                        if (!tagMeta.hasCover) {
                            byte[] pic = mmr.getEmbeddedPicture();
                            if (pic != null && pic.length > 0) {
                                tagMeta.hasCover = true;
                            }
                        }
                        if (title.isEmpty() || isDirtyText(title)) {
                            String t = recoverMojibake(safeTrim(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)));
                            if (!t.isEmpty() && !isDirtyText(t)) title = t;
                        }
                        if (artist.isEmpty() || isDirtyText(artist)) {
                            String a = recoverMojibake(safeTrim(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)));
                            if (!a.isEmpty() && !"<unknown>".equalsIgnoreCase(a) && !isDirtyText(a)) artist = a;
                        }
                        if (album.isEmpty() || isDirtyText(album)) {
                            String b = recoverMojibake(safeTrim(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)));
                            if (!b.isEmpty() && !"<unknown>".equalsIgnoreCase(b) && !isDirtyText(b)) album = b;
                        }
                        if (durationMs == 0L) {
                            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                            if (d != null) {
                                try {
                                    durationMs = Long.parseLong(d.trim());
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        }
                    } catch (Exception ignored) {
                        if (mmr != null) {
                            try {
                                mmr.release();
                            } catch (Exception ignored2) {
                            }
                            mmr = null;
                        }
                    }
                }

                // Clean dirty ?-corrupted strings using filename heuristics when possible
                if (isDirtyText(title) || isDirtyText(artist)) {
                    String stem = baseNameRaw(item.name);
                    int sep = stem.indexOf(" - ");
                    if (sep > 0) {
                        String fnTitle = stem.substring(0, sep).trim();
                        String fnArtist = stem.substring(sep + 3).trim();
                        if (isDirtyText(title) && !fnTitle.isEmpty()) title = fnTitle;
                        if (isDirtyText(artist) && !fnArtist.isEmpty()) artist = fnArtist;
                    } else if (isDirtyText(title) && !stem.isEmpty()) {
                        title = stem;
                    }
                }

                boolean hasCover = tagMeta.hasCover;

                if ((i + 1) % 50 == 0 || i + 1 == total) {
                    JSObject prog = new JSObject();
                    prog.put("scanned", i + 1);
                    prog.put("total", total);
                    notifyListeners("scanProgress", prog);
                }

                String base = (item.path.contains(".")
                        ? item.path.substring(0, item.path.lastIndexOf('.'))
                        : item.path).toLowerCase(Locale.ROOT);
                String lrcText = tagMeta.lyrics;
                Uri lrcUri = lrcs.get(base);
                if (lrcUri != null) {
                    String sidecar = readSmallText(cr, lrcUri);
                    lrcText = pickBetterLyrics(lrcText, sidecar);
                }

                JSObject obj = new JSObject();
                obj.put("uri", item.uri.toString());
                obj.put("name", item.name);
                obj.put("path", item.path);
                obj.put("title", title);
                obj.put("artist", artist);
                obj.put("album", album);
                obj.put("durationMs", durationMs);
                obj.put("mtime", item.mtime);
                obj.put("hasCover", hasCover);
                obj.put("lrcText", lrcText);
                out.put(obj);
            }
        } finally {
            if (mmr != null) {
                try {
                    mmr.release();
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    private static final Pattern LRC_SYNC_RE = Pattern.compile("\\[\\d{1,3}:\\d{1,2}(?:[.:,]\\d{1,3})?\\]");

    private static String pickBetterLyrics(String cur, String next) {
        String n = next == null ? "" : next.trim();
        if (n.isEmpty()) return cur == null ? "" : cur;
        String c = cur == null ? "" : cur.trim();
        if (c.isEmpty()) return n;
        boolean cSync = LRC_SYNC_RE.matcher(c).find();
        boolean nSync = LRC_SYNC_RE.matcher(n).find();
        if (!cSync && nSync) return n;
        if (cSync == nSync && n.length() > c.length()) return n;
        return c;
    }

    private static String baseNameRaw(String pathOrName) {
        if (pathOrName == null) return "";
        int slash = pathOrName.lastIndexOf('/');
        String file = slash >= 0 ? pathOrName.substring(slash + 1) : pathOrName;
        int dot = file.lastIndexOf('.');
        return (dot > 0 ? file.substring(0, dot) : file).trim();
    }

    private static String baseNameLower(String pathOrName) {
        return baseNameRaw(pathOrName).toLowerCase(Locale.ROOT);
    }

    private static final Pattern DIRTY_Q_ISOLATED = Pattern.compile("[\\p{L}]\\?[\\p{L}]|\\?[A-ZÀÁÂÃÈÉÊÌÍÒÓÔÕÙÚÝĂĐĨŨƠƯẠ-Ỹ]|\\?{2,}");
    private static final Pattern DIRTY_CASE_MOJIBAKE = Pattern.compile("(?:[A-Z]{2}[\\u00E0-\\u00FF]|[a-z][A-Z](?:\\s|$).*[\\u0080-\\u00FF]|\\+[\\u4E00-\\u9FFF])");

    private static boolean isDirtyText(String s) {
        if (s == null) return true;
        String t = s.trim();
        if (t.isEmpty() || "<unknown>".equalsIgnoreCase(t)) return true;
        if (t.indexOf('\uFFFD') >= 0) return true;
        if (DIRTY_Q_ISOLATED.matcher(t).find() || DIRTY_CASE_MOJIBAKE.matcher(t).find()) return true;
        if (t.startsWith("\\") || t.contains("\\f") || t.contains("\\u") || t.endsWith("<") || t.endsWith(">")) return true;
        if (t.matches("^[+%\\\\<>].*")) return true;
        int latinExt = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) return true;
            if ((c >= 0x2200 && c <= 0x27BF) || (c >= 0xE000 && c <= 0xF8FF)) return true;
            if (c >= 0x80 && c <= 0xFF) latinExt++;
        }
        return latinExt > 0 && (latinExt * 2 >= t.length() || t.matches(".*[¿¡×÷ØøÞþðÐ¤¦§¨©ª¬®¯±µ¶·¸¹º¼½¾].*"));
    }

    private static String findSiblingLrcText(Context ctx, ContentResolver cr, Uri trackUri, String nameHint) {
        try {
            if (DocumentsContract.isDocumentUri(ctx, trackUri)) {
                String docId = DocumentsContract.getDocumentId(trackUri);
                int dot = docId.lastIndexOf('.');
                if (dot > 0) {
                    String baseDocId = docId.substring(0, dot);
                    for (String ext : new String[]{".lrc", ".LRC"}) {
                        try {
                            Uri lrcUri = DocumentsContract.buildDocumentUriUsingTree(trackUri, baseDocId + ext);
                            String txt = readSmallText(cr, lrcUri);
                            if (!txt.trim().isEmpty()) return txt;
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private Map<String, Uri> collectTreeLrcMap(ContentResolver cr) {
        Map<String, Uri> map = new HashMap<>();
        String[] proj = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        for (String uStr : loadTreeUris()) {
            try {
                Uri treeUri = Uri.parse(uStr);
                String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                ArrayDeque<String> q = new ArrayDeque<>();
                q.add(rootDocId);
                while (!q.isEmpty()) {
                    String dirId = q.poll();
                    Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId);
                    try (Cursor c = cr.query(childrenUri, proj, null, null, null)) {
                        if (c == null) continue;
                        int idxId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                        int idxName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                        int idxMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                        while (c.moveToNext()) {
                            String docId = idxId >= 0 ? c.getString(idxId) : null;
                            String dName = idxName >= 0 ? c.getString(idxName) : null;
                            String mime = idxMime >= 0 ? c.getString(idxMime) : "";
                            if (docId == null || dName == null || dName.startsWith(".")) continue;
                            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                                q.add(docId);
                            } else if (dName.toLowerCase(Locale.ROOT).endsWith(".lrc")) {
                                Uri lrcUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                                map.putIfAbsent(baseNameLower(dName), lrcUri);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return map;
    }

    private static HeaderTagMeta inspectHeaderTags(ContentResolver cr, Uri uri, String name) {
        HeaderTagMeta out = new HeaderTagMeta();
        try (InputStream rawIs = cr.openInputStream(uri)) {
            if (rawIs != null) {
                BufferedInputStream bis = new BufferedInputStream(rawIs, 32768);
                byte[] head12 = new byte[12];
                int n = readUpTo(bis, head12, 0, 12);
                if (n >= 4) {
                    if (head12[0] == 'I' && head12[1] == 'D' && head12[2] == '3' && n >= 10) {
                        InputStream id3BodyStream = n > 10
                                ? new SequenceInputStream(new ByteArrayInputStream(head12, 10, n - 10), bis)
                                : bis;
                        parseId3Stream(head12, id3BodyStream, out);
                        if (out.lyrics.isEmpty()) {
                            byte[] nextHdr = new byte[10];
                            int rn = readUpTo(id3BodyStream, nextHdr, 0, 10);
                            if (rn == 10 && nextHdr[0] == 'I' && nextHdr[1] == 'D' && nextHdr[2] == '3') {
                                parseId3Stream(nextHdr, id3BodyStream, out);
                            }
                        }
                    } else if (head12[0] == 'f' && head12[1] == 'L' && head12[2] == 'a' && head12[3] == 'C') {
                        InputStream flacStream = n > 4
                                ? new SequenceInputStream(new ByteArrayInputStream(head12, 4, n - 4), bis)
                                : bis;
                        parseFlacStream(flacStream, out);
                    } else if (head12[0] == 'O' && head12[1] == 'g' && head12[2] == 'g' && head12[3] == 'S') {
                        parseOggStream(head12, n, bis, out);
                    } else if (n >= 8 && head12[4] == 'f' && head12[5] == 't' && head12[6] == 'y' && head12[7] == 'p') {
                        parseMp4Uri(cr, uri, out);
                    } else {
                        // Some files have leading zero padding or RIFF/WAV wrapper before ID3
                        byte[] probe = new byte[4096];
                        System.arraycopy(head12, 0, probe, 0, n);
                        int extra = readUpTo(bis, probe, n, probe.length - n);
                        int pLen = n + Math.max(0, extra);
                        int id3Off = indexOfAscii(probe, "ID3");
                        if (id3Off >= 0 && id3Off + 10 <= pLen) {
                            byte[] subHdr = Arrays.copyOfRange(probe, id3Off, id3Off + 10);
                            int restStart = id3Off + 10;
                            InputStream restStream = restStart < pLen
                                    ? new SequenceInputStream(new ByteArrayInputStream(probe, restStart, pLen - restStart), bis)
                                    : bis;
                            parseId3Stream(subHdr, restStream, out);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (!out.parsed && (lower.endsWith(".m4a") || lower.endsWith(".mp4"))) {
            parseMp4Uri(cr, uri, out);
        }
        if (lower.endsWith(".mp3") && (out.title.isEmpty() || out.artist.isEmpty() || out.album.isEmpty() || out.lyrics.isEmpty())) {
            parseTailTags(cr, uri, out);
        }
        return out;
    }

    private static int lastIndexOfAscii(byte[] haystack, String needle, int limit) {
        byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
        for (int i = Math.min(limit, haystack.length) - n.length; i >= 0; i--) {
            boolean ok = true;
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) {
                    ok = false;
                    break;
                }
            }
            if (ok) return i;
        }
        return -1;
    }

    private static void parseTailTags(ContentResolver cr, Uri uri, HeaderTagMeta out) {
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r")) {
            if (pfd == null) return;
            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                FileChannel ch = fis.getChannel();
                long fileSize = ch.size();
                if (fileSize < 128) return;
                int tailLen = (int) Math.min(131072L, fileSize);
                byte[] tail = new byte[tailLen];
                ch.position(fileSize - tailLen);
                ByteBuffer bb = ByteBuffer.wrap(tail);
                while (bb.hasRemaining()) {
                    if (ch.read(bb) < 0) break;
                }
                int read = bb.position();
                int v1Off = -1;
                if (read >= 128 && tail[read - 128] == 'T' && tail[read - 127] == 'A' && tail[read - 126] == 'G') {
                    v1Off = read - 128;
                    if (out.title.isEmpty()) out.title = decodeLatinOrUtf8(tail, v1Off + 3, 30);
                    if (out.artist.isEmpty()) out.artist = decodeLatinOrUtf8(tail, v1Off + 33, 30);
                    if (out.album.isEmpty()) out.album = decodeLatinOrUtf8(tail, v1Off + 63, 30);
                }
                // Check ID3v2.4 footer ("3DI") before EOF or before ID3v1 TAG
                int footerEnd = v1Off >= 0 ? v1Off : read;
                if (footerEnd >= 20 && tail[footerEnd - 10] == '3' && tail[footerEnd - 9] == 'D' && tail[footerEnd - 8] == 'I') {
                    int fOff = footerEnd - 10;
                    int ver = tail[fOff + 3] & 0xFF;
                    int flags = tail[fOff + 5] & 0xFF;
                    int tagSize = readSynchsafe(tail, fOff + 6);
                    int bodyStart = fOff - tagSize;
                    if (tagSize > 0 && bodyStart >= 10 && tail[bodyStart - 10] == 'I' && tail[bodyStart - 9] == 'D' && tail[bodyStart - 8] == '3') {
                        byte[] rawBody = Arrays.copyOfRange(tail, bodyStart, fOff);
                        boolean globalUnsync = (flags & 0x80) != 0;
                        HeaderTagMeta fMeta = new HeaderTagMeta();
                        parseId3FramesFromBytes(rawBody, calcStartPos(rawBody, ver, flags), ver, true, globalUnsync, fMeta);
                        mergeHeaderTagMeta(out, fMeta);
                    }
                }
                // Check APEv2 footer ("APETAGEX") near end of file (prefer footer)
                int apeIdx = lastIndexOfAscii(tail, "APETAGEX", read);
                if (apeIdx >= 0 && apeIdx + 32 <= read) {
                    int ver = readUint32LEInt(tail, apeIdx + 8);
                    int tagBytes = readUint32LEInt(tail, apeIdx + 12);
                    int itemCount = readUint32LEInt(tail, apeIdx + 16);
                    int flags = readUint32LEInt(tail, apeIdx + 20);
                    if (ver == 2000 && tagBytes > 32 && tagBytes <= read && itemCount > 0 && itemCount < 256) {
                        boolean isFooter = (flags & (1 << 29)) == 0;
                        int itemsStart = isFooter ? Math.max(0, apeIdx - (tagBytes - 32)) : (apeIdx + 32);
                        int itemsEnd = isFooter ? apeIdx : Math.min(read, apeIdx + tagBytes);
                        parseApeItems(tail, itemsStart, itemsEnd, itemCount, out);
                    }
                }
                // Check Lyrics3v2 ("LYRICSBEGIN" ... "LYRICS200")
                int l3End = indexOfAscii(tail, "LYRICS200");
                int l3Beg = indexOfAscii(tail, "LYRICSBEGIN");
                if (l3Beg >= 0 && l3End > l3Beg + 11) {
                    parseLyrics3v2(tail, l3Beg + 11, l3End, out);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void parseLyrics3v2(byte[] buf, int start, int end, HeaderTagMeta out) {
        int p = start;
        while (p + 8 <= end) {
            String fieldId = new String(buf, p, 3, StandardCharsets.US_ASCII);
            p += 3;
            int fLen;
            try {
                fLen = Integer.parseInt(new String(buf, p, 5, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                break;
            }
            p += 5;
            if (fLen < 0 || p + fLen > end) break;
            if ("LYR".equals(fieldId) && fLen > 0) {
                String txt = decodeSmartBytes(buf, p, p + fLen);
                out.lyrics = pickBetterLyrics(out.lyrics, txt);
            } else if ("ETT".equals(fieldId) && fLen > 0 && out.title.isEmpty()) {
                out.title = decodeSmartBytes(buf, p, p + fLen);
            } else if ("EAR".equals(fieldId) && fLen > 0 && out.artist.isEmpty()) {
                out.artist = decodeSmartBytes(buf, p, p + fLen);
            } else if ("EAL".equals(fieldId) && fLen > 0 && out.album.isEmpty()) {
                out.album = decodeSmartBytes(buf, p, p + fLen);
            }
            p += fLen;
        }
    }

    private static void parseApeItems(byte[] buf, int start, int end, int itemCount, HeaderTagMeta out) {
        int p = start;
        for (int i = 0; i < itemCount && p + 8 <= end; i++) {
            int valLen = readUint32LEInt(buf, p);
            int itemFlags = readUint32LEInt(buf, p + 4);
            p += 8;
            int keyStart = p;
            while (p < end && buf[p] != 0) p++;
            if (p >= end) break;
            String key = new String(buf, keyStart, p - keyStart, StandardCharsets.US_ASCII).trim().toUpperCase(Locale.ROOT);
            p++; // skip NUL
            if (valLen < 0 || p + valLen > end) break;
            int type = (itemFlags >> 1) & 0x03;
            if (type == 0) { // text item
                String val = decodeSmartBytes(buf, p, p + valLen);
                if ("TITLE".equals(key) && out.title.isEmpty()) out.title = val;
                else if ("ARTIST".equals(key) && out.artist.isEmpty()) out.artist = val;
                else if ("ALBUM".equals(key) && out.album.isEmpty()) out.album = val;
                else if (key.contains("LYRIC") || "LRC".equals(key)) {
                    out.lyrics = pickBetterLyrics(out.lyrics, val);
                }
            } else if (type == 1 && key.startsWith("COVER ART") && valLen > 16) {
                out.hasCover = true;
            }
            p += valLen;
        }
    }

    private static String decodeLatinOrUtf8(byte[] buf, int off, int len) {
        int end = off + len;
        while (end > off && (buf[end - 1] == 0 || buf[end - 1] == ' ')) end--;
        if (end <= off) return "";
        return decodeSmartBytes(buf, off, end);
    }

    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF)) return true;
        }
        return false;
    }

    private static String tryStrictCharset(byte[] bytes, int start, int len, String charsetName) {
        try {
            if (!Charset.isSupported(charsetName)) return null;
            CharsetDecoder dec = Charset.forName(charsetName).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer cb = dec.decode(ByteBuffer.wrap(bytes, start, len));
            String s = cb.toString();
            if (s.indexOf('\uFFFD') >= 0) return null;
            return s;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String decodeSmartBytes(byte[] buf, int start, int end) {
        return decodeSmartBytes(buf, start, end, false);
    }

    private static String decodeSmartBytes(byte[] buf, int start, int end, boolean isLyrics) {
        if (start >= end) return "";
        int len = end - start;
        // Detect BOM or unlabelled UTF-16 even inside enc=0 frames
        if (len >= 2 && ((buf[start] == (byte) 0xFF && buf[start + 1] == (byte) 0xFE)
                || (buf[start] == (byte) 0xFE && buf[start + 1] == (byte) 0xFF))) {
            Charset cs = (buf[start] == (byte) 0xFE) ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
            String raw16 = new String(buf, start + 2, len - 2, cs);
            String cleaned = isLyrics
                    ? raw16.replace("\0", "").replace("\uFEFF", "").trim()
                    : (raw16.indexOf('\0') >= 0 ? raw16.substring(0, raw16.indexOf('\0')) : raw16).trim();
            return recoverMojibake(cleaned);
        }
        if (len >= 4) {
            int evenZero = 0, oddZero = 0, pairs = len / 2;
            for (int i = start; i + 1 < end; i += 2) {
                if (buf[i] == 0 && buf[i + 1] != 0) evenZero++;
                if (buf[i + 1] == 0 && buf[i] != 0) oddZero++;
            }
            if ((evenZero >= Math.max(2, pairs / 2) && oddZero == 0)
                    || (oddZero >= Math.max(2, pairs / 2) && evenZero == 0)) {
                Charset cs = evenZero > oddZero ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
                String raw16 = new String(buf, start, len, cs);
                String cleaned = isLyrics
                        ? raw16.replace("\0", "").replace("\uFEFF", "").trim()
                        : (raw16.indexOf('\0') >= 0 ? raw16.substring(0, raw16.indexOf('\0')) : raw16).trim();
                return recoverMojibake(cleaned);
            }
        }
        boolean hasHighBit = false;
        for (int i = start; i < end; i++) {
            if ((buf[i] & 0x80) != 0) {
                hasHighBit = true;
                break;
            }
        }
        if (!hasHighBit) {
            String ascii = new String(buf, start, len, StandardCharsets.US_ASCII);
            if (isLyrics) return ascii.replace("\0", "").trim();
            int nul = ascii.indexOf('\0');
            return (nul >= 0 ? ascii.substring(0, nul) : ascii).trim();
        }
        String u8 = tryStrictCharset(buf, start, len, "UTF-8");
        if (u8 != null) {
            if (isLyrics) return recoverMojibake(u8.replace("\0", "").replace("\uFEFF", "").trim());
            int nul = u8.indexOf('\0');
            return recoverMojibake((nul >= 0 ? u8.substring(0, nul) : u8).trim());
        }
        String gb = tryStrictCharset(buf, start, len, "GB18030");
        if (gb == null) gb = tryStrictCharset(buf, start, len, "GBK");
        if (gb != null && containsCjk(gb)) {
            if (isLyrics) return gb.replace("\0", "").trim();
            int nul = gb.indexOf('\0');
            return (nul >= 0 ? gb.substring(0, nul) : gb).trim();
        }
        String w1258 = tryStrictCharset(buf, start, len, "windows-1258");
        if (w1258 != null) {
            if (isLyrics) {
                String clean = w1258.replace("\0", "").trim();
                if (!clean.isEmpty()) return clean;
            } else {
                int nul = w1258.indexOf('\0');
                String clean = (nul >= 0 ? w1258.substring(0, nul) : w1258).trim();
                if (!clean.isEmpty()) return clean;
            }
        }
        String iso = new String(buf, start, len, StandardCharsets.ISO_8859_1);
        if (isLyrics) return recoverMojibake(iso.replace("\0", "").trim());
        int nul = iso.indexOf('\0');
        return recoverMojibake((nul >= 0 ? iso.substring(0, nul) : iso).trim());
    }

    private static String recoverMojibake(String s) {
        if (s == null || s.isEmpty()) return "";
        boolean hasHighLatin1 = false;
        byte[] raw = new byte[s.length()];
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 0xFF) return s;
            if (c >= 0x80) hasHighLatin1 = true;
            raw[i] = (byte) c;
        }
        if (!hasHighLatin1) return s;
        String u8 = tryStrictCharset(raw, 0, raw.length, "UTF-8");
        if (u8 != null && !u8.equals(s)) return u8.trim();
        String gb = tryStrictCharset(raw, 0, raw.length, "GB18030");
        if (gb == null) gb = tryStrictCharset(raw, 0, raw.length, "GBK");
        if (gb != null && containsCjk(gb)) return gb.trim();
        return s;
    }

    private static int calcStartPos(byte[] body, int ver, int flags) {
        int startPos = 0;
        if (ver >= 3 && (flags & 0x40) != 0 && body.length >= 4) {
            int extSize = ver == 4 ? readSynchsafe(body, 0) : readUint32BEInt(body, 0);
            int toSkip = ver == 4 ? Math.max(4, extSize) : (4 + Math.max(0, extSize));
            if (toSkip < body.length) startPos = toSkip;
        }
        return startPos;
    }

    private static void mergeHeaderTagMeta(HeaderTagMeta dst, HeaderTagMeta src) {
        if (src == null) return;
        if (src.hasCover) dst.hasCover = true;
        if ((dst.title.isEmpty() || isDirtyText(dst.title)) && !src.title.isEmpty() && !isDirtyText(src.title)) {
            dst.title = src.title;
        }
        if ((dst.artist.isEmpty() || isDirtyText(dst.artist)) && !src.artist.isEmpty() && !isDirtyText(src.artist)) {
            dst.artist = src.artist;
        }
        if ((dst.album.isEmpty() || isDirtyText(dst.album)) && !src.album.isEmpty() && !isDirtyText(src.album)) {
            dst.album = src.album;
        }
        dst.lyrics = pickBetterLyrics(dst.lyrics, src.lyrics);
    }

    private static void parseId3Stream(byte[] hdr, InputStream is, HeaderTagMeta out) throws IOException {
        int ver = hdr[3] & 0xFF;
        int flags = hdr[5] & 0xFF;
        int tagSize = ((hdr[6] & 0x7F) << 21) | ((hdr[7] & 0x7F) << 14) | ((hdr[8] & 0x7F) << 7) | (hdr[9] & 0x7F);
        if (tagSize <= 0 || tagSize > 24 * 1024 * 1024) return;
        out.parsed = true;

        // Buffer tags up to 8 MB in memory so we can handle global unsync safely without corrupting post-APIC frames
        if (tagSize <= 8 * 1024 * 1024) {
            byte[] rawBody = new byte[tagSize];
            int actual = readUpTo(is, rawBody, 0, tagSize);
            if (actual <= 0) return;
            if (actual < tagSize) {
                byte[] trimmed = new byte[actual];
                System.arraycopy(rawBody, 0, trimmed, 0, actual);
                rawBody = trimmed;
            }
            boolean globalUnsync = (flags & 0x80) != 0;
            HeaderTagMeta rawParsed = new HeaderTagMeta();
            parseId3FramesFromBytes(rawBody, calcStartPos(rawBody, ver, flags), ver, true, globalUnsync, rawParsed);
            mergeHeaderTagMeta(out, rawParsed);
            if (globalUnsync) {
                byte[] unBody = undoUnsync(rawBody);
                HeaderTagMeta unParsed = new HeaderTagMeta();
                parseId3FramesFromBytes(unBody, calcStartPos(unBody, ver, flags), ver, false, false, unParsed);
                mergeHeaderTagMeta(out, unParsed);
            }
            return;
        }

        int remaining = tagSize;
        if (ver >= 3 && (flags & 0x40) != 0 && remaining >= 4) {
            byte[] extHdr = new byte[4];
            if (!readFully(is, extHdr, 4)) return;
            remaining -= 4;
            int extSize = ver == 4
                    ? readSynchsafe(extHdr, 0)
                    : readUint32BEInt(extHdr, 0);
            int toSkip = Math.max(0, Math.min(remaining, ver == 4 ? extSize - 4 : extSize));
            skipFully(is, toSkip);
            remaining -= toSkip;
        }

        int frameHdrLen = ver == 2 ? 6 : 10;
        byte[] fHdr = new byte[10];
        while (remaining >= frameHdrLen) {
            if (!readFully(is, fHdr, frameHdrLen)) break;
            remaining -= frameHdrLen;
            if (fHdr[0] == 0) break;

            String id;
            int fSize;
            int fFlags = 0;
            if (ver == 2) {
                id = new String(fHdr, 0, 3, StandardCharsets.US_ASCII);
                fSize = ((fHdr[3] & 0xFF) << 16) | ((fHdr[4] & 0xFF) << 8) | (fHdr[5] & 0xFF);
            } else {
                id = new String(fHdr, 0, 4, StandardCharsets.US_ASCII);
                if (ver == 4) {
                    boolean validSynchsafe = ((fHdr[4] | fHdr[5] | fHdr[6] | fHdr[7]) & 0x80) == 0;
                    fSize = validSynchsafe ? readSynchsafe(fHdr, 4) : readUint32BEInt(fHdr, 4);
                    if (fSize <= 0 || fSize > remaining) {
                        int alt = readUint32BEInt(fHdr, 4);
                        if (alt > 0 && alt <= remaining) fSize = alt;
                    }
                } else {
                    fSize = readUint32BEInt(fHdr, 4);
                }
                fFlags = ((fHdr[8] & 0xFF) << 8) | (fHdr[9] & 0xFF);
            }
            if (fSize < 0 || fSize > remaining) break;
            if (fSize == 0) continue;
            remaining -= fSize;

            if ("APIC".equals(id) || "PIC".equals(id)) {
                out.hasCover = true;
                skipFully(is, fSize);
                continue;
            }

            boolean wantFrame = "TIT2".equals(id) || "TPE1".equals(id) || "TALB".equals(id)
                    || "TT2".equals(id) || "TP1".equals(id) || "TAL".equals(id)
                    || "USLT".equals(id) || "SYLT".equals(id) || "TXXX".equals(id)
                    || "COMM".equals(id) || "ULT".equals(id) || "SLT".equals(id);

            if (!wantFrame || fSize > 1024 * 1024) {
                skipFully(is, fSize);
                continue;
            }

            byte[] data = new byte[fSize];
            if (!readFully(is, data, fSize)) break;
            if (ver == 4 && ((fFlags & 0x02) != 0 || (flags & 0x80) != 0)) {
                data = undoUnsync(data);
            }
            handleId3Frame(id, data, out);
        }
    }

    private static boolean isLikelyFrameBoundary(byte[] body, int offset, int end) {
        if (offset == end) return true;
        if (offset + 4 > end) return false;
        if (body[offset] == 0 && body[offset + 1] == 0 && body[offset + 2] == 0 && body[offset + 3] == 0) {
            return true;
        }
        for (int i = 0; i < 4; i++) {
            int b = body[offset + i] & 0xFF;
            boolean ok = (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9');
            if (!ok) return false;
        }
        return true;
    }

    private static void parseId3FramesFromBytes(byte[] body, int startPos, int ver, boolean frameUnsyncCheck, boolean globalUnsync, HeaderTagMeta out) {
        int pos = startPos;
        int end = body.length;
        int frameHdrLen = ver == 2 ? 6 : 10;
        while (pos + frameHdrLen <= end) {
            if (body[pos] == 0) {
                // Skip brief null-byte gaps left between frames by buggy taggers
                int z = 0;
                while (pos + z < end && body[pos + z] == 0 && z < 64) z++;
                if (z >= 64 || pos + z + frameHdrLen > end || !isLikelyFrameBoundary(body, pos + z, end)) {
                    break;
                }
                pos += z;
                continue;
            }
            String id;
            int fSize;
            int fFlags = 0;
            if (ver == 2) {
                id = new String(body, pos, 3, StandardCharsets.US_ASCII);
                fSize = ((body[pos + 3] & 0xFF) << 16) | ((body[pos + 4] & 0xFF) << 8) | (body[pos + 5] & 0xFF);
            } else {
                id = new String(body, pos, 4, StandardCharsets.US_ASCII);
                fFlags = ((body[pos + 8] & 0xFF) << 8) | (body[pos + 9] & 0xFF);
                if (ver == 4) {
                    boolean validSynchsafe = ((body[pos + 4] | body[pos + 5] | body[pos + 6] | body[pos + 7]) & 0x80) == 0;
                    int ssSize = validSynchsafe ? readSynchsafe(body, pos + 4) : -1;
                    int beSize = readUint32BEInt(body, pos + 4);
                    if (ssSize > 0 && pos + frameHdrLen + ssSize <= end && isLikelyFrameBoundary(body, pos + frameHdrLen + ssSize, end)) {
                        fSize = ssSize;
                    } else if (beSize > 0 && pos + frameHdrLen + beSize <= end && isLikelyFrameBoundary(body, pos + frameHdrLen + beSize, end)) {
                        fSize = beSize;
                    } else if (ssSize > 0 && pos + frameHdrLen + ssSize <= end) {
                        fSize = ssSize;
                    } else {
                        fSize = beSize;
                    }
                } else {
                    fSize = readUint32BEInt(body, pos + 4);
                }
            }
            if (fSize < 0 || pos + frameHdrLen + fSize > end) break;
            if (fSize == 0) {
                pos += frameHdrLen;
                continue;
            }
            int dataStart = pos + frameHdrLen;
            pos += frameHdrLen + fSize;

            if ("APIC".equals(id) || "PIC".equals(id)) {
                out.hasCover = true;
                continue;
            }
            boolean wantFrame = "TIT2".equals(id) || "TPE1".equals(id) || "TALB".equals(id)
                    || "TT2".equals(id) || "TP1".equals(id) || "TAL".equals(id)
                    || "USLT".equals(id) || "SYLT".equals(id) || "TXXX".equals(id)
                    || "COMM".equals(id) || "ULT".equals(id) || "SLT".equals(id);
            if (!wantFrame || fSize > 1024 * 1024) continue;

            byte[] data = new byte[fSize];
            System.arraycopy(body, dataStart, data, 0, fSize);
            if (frameUnsyncCheck && ((fFlags & 0x02) != 0 || globalUnsync)) {
                data = undoUnsync(data);
            }
            // Strip optional ID3v2.4 Data Length Indicator / Grouping Identity prefix before decoding
            if (ver == 4 && data.length > 0) {
                int skip = 0;
                if ((fFlags & 0x40) != 0) skip += 1;
                if ((fFlags & 0x01) != 0 && (fFlags & 0x08) == 0 && data.length - skip > 4) {
                    int candEnc = data[skip + 4] & 0xFF;
                    if (candEnc <= 3) skip += 4;
                }
                if (skip > 0 && skip < data.length) {
                    data = Arrays.copyOfRange(data, skip, data.length);
                }
            }
            handleId3Frame(id, data, out);
        }
        if (ver >= 3 && out.lyrics.isEmpty()) {
            scanRawUsltSyltFallback(body, ver, frameUnsyncCheck, globalUnsync, out);
        }
    }

    private static boolean isLangAscii(byte b) {
        return (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || b == 0;
    }

    private static void scanRawUsltSyltFallback(byte[] body, int ver, boolean frameUnsyncCheck, boolean globalUnsync, HeaderTagMeta out) {
        int end = body.length;
        for (int p = 0; p + 15 <= end; p++) {
            boolean isUslt = body[p] == 'U' && body[p + 1] == 'S' && body[p + 2] == 'L' && body[p + 3] == 'T';
            boolean isSylt = !isUslt && body[p] == 'S' && body[p + 1] == 'Y' && body[p + 2] == 'L' && body[p + 3] == 'T';
            if (!isUslt && !isSylt) continue;
            int fFlags = ((body[p + 8] & 0xFF) << 8) | (body[p + 9] & 0xFF);
            int ssSize = ((body[p + 4] | body[p + 5] | body[p + 6] | body[p + 7]) & 0x80) == 0 ? readSynchsafe(body, p + 4) : -1;
            int beSize = readUint32BEInt(body, p + 4);
            int fSize = (ver == 4 && ssSize > 4 && p + 10 + ssSize <= end) ? ssSize : beSize;
            if (fSize <= 4 || fSize > 1024 * 1024 || p + 10 + fSize > end) {
                if (ssSize > 4 && ssSize <= 1024 * 1024 && p + 10 + ssSize <= end) fSize = ssSize;
                else continue;
            }
            byte[] data = Arrays.copyOfRange(body, p + 10, p + 10 + fSize);
            if (frameUnsyncCheck && ((fFlags & 0x02) != 0 || globalUnsync)) {
                data = undoUnsync(data);
            }
            if (ver == 4 && data.length > 5 && (fFlags & 0x01) != 0 && (data[4] & 0xFF) <= 3) {
                data = Arrays.copyOfRange(data, 4, data.length);
            }
            if (data.length < 5) continue;
            int enc = data[0] & 0xFF;
            if (enc > 3 || !isLangAscii(data[1]) || !isLangAscii(data[2]) || !isLangAscii(data[3])) continue;
            handleId3Frame(isUslt ? "USLT" : "SYLT", data, out);
            p += 10 + fSize - 1;
        }
    }

    private static void handleId3Frame(String id, byte[] data, HeaderTagMeta out) {
        if ("TIT2".equals(id) || "TT2".equals(id)) {
            if (data.length > 1) {
                String v = decodeId3Text(data[0] & 0xFF, data, 1, data.length, false, null).trim();
                if (!v.isEmpty()) out.title = v;
            }
        } else if ("TPE1".equals(id) || "TP1".equals(id)) {
            if (data.length > 1) {
                String v = decodeId3Text(data[0] & 0xFF, data, 1, data.length, false, null).trim();
                if (!v.isEmpty()) out.artist = v;
            }
        } else if ("TALB".equals(id) || "TAL".equals(id)) {
            if (data.length > 1) {
                String v = decodeId3Text(data[0] & 0xFF, data, 1, data.length, false, null).trim();
                if (!v.isEmpty()) out.album = v;
            }
        } else if ("USLT".equals(id) || "ULT".equals(id)) {
            out.lyrics = pickBetterLyrics(out.lyrics, parseUsltBytes(data));
        } else if ("SYLT".equals(id) || "SLT".equals(id)) {
            out.lyrics = pickBetterLyrics(out.lyrics, parseSyltBytes(data));
        } else if ("COMM".equals(id) && data.length > 5) {
            String comment = parseUsltBytes(data).trim();
            if ((LRC_SYNC_RE.matcher(comment).find())
                    || (out.lyrics.isEmpty() && comment.length() >= 30 && (comment.contains("\n") || comment.contains("\r")))) {
                out.lyrics = pickBetterLyrics(out.lyrics, comment);
            }
        } else if ("TXXX".equals(id) && data.length > 2) {
            int enc = data[0] & 0xFF;
            int descEnd = findId3Terminator(data, 1, enc);
            int termLen = (enc == 1 || enc == 2) ? 2 : 1;
            int descSliceEnd = Math.max(1, descEnd - termLen);
            String desc = decodeId3Text(enc, data, 1, descSliceEnd, false, null).trim().toUpperCase(Locale.ROOT);
            String val = descEnd < data.length ? decodeId3Text(enc, data, descEnd, data.length, true, null).trim() : "";
            if (!val.isEmpty() && (desc.contains("LYRIC") || "LRC".equals(desc) || desc.contains("LRC")
                    || (desc.isEmpty() && LRC_SYNC_RE.matcher(val).find()))) {
                out.lyrics = pickBetterLyrics(out.lyrics, val);
            }
        }
    }

    private static int findId3Terminator(byte[] data, int start, int enc) {
        int i = start;
        if (enc == 1 || enc == 2) {
            while (i + 1 < data.length && !(data[i] == 0 && data[i + 1] == 0)) i += 2;
            return i + 1 < data.length ? i + 2 : data.length;
        }
        while (i < data.length && data[i] != 0) i++;
        return i < data.length ? i + 1 : data.length;
    }

    private static boolean hasNonNullBytes(byte[] data, int start, int end) {
        for (int i = start; i < end; i++) {
            if (data[i] != 0) return true;
        }
        return false;
    }

    private static String parseUsltBytes(byte[] data) {
        if (data.length < 5) return "";
        int enc = data[0] & 0xFF;
        int i = 4;
        Charset hintedUtf16 = null;
        if (enc == 1 || enc == 2) {
            boolean startsBom = i + 1 < data.length && ((data[i] == (byte) 0xFF && data[i + 1] == (byte) 0xFE)
                    || (data[i] == (byte) 0xFE && data[i + 1] == (byte) 0xFF));
            if (startsBom && i + 3 < data.length && data[i + 2] == 0 && data[i + 3] == 0) {
                // Empty UTF-16 descriptor with BOM+null (e.g. FF FE 00 00 before FF FE <lyrics>)
                hintedUtf16 = (data[i] == (byte) 0xFE) ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
                i += 4;
                if (i + 2 < data.length && data[i] == 0 && ((data[i + 1] == (byte) 0xFF && data[i + 2] == (byte) 0xFE)
                        || (data[i + 1] == (byte) 0xFE && data[i + 2] == (byte) 0xFF))) {
                    i += 1;
                }
            } else if (startsBom) {
                // Wait: what if descriptor text exists after BOM before 00 00 and real lyrics?
                int next = findId3Terminator(data, i, enc);
                if (next < data.length && hasNonNullBytes(data, next, data.length) && (next - i) <= 96) {
                    String maybeDesc = decodeId3Text(enc, data, i, Math.max(i, next - 2), false, null);
                    if (!maybeDesc.contains("\n") && !maybeDesc.contains("\r") && !LRC_SYNC_RE.matcher(maybeDesc).find()) {
                        hintedUtf16 = (data[i] == (byte) 0xFE) ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
                        i = next;
                    }
                }
            } else if (i + 2 < data.length && data[i] == 0 && ((data[i + 1] == (byte) 0xFF && data[i + 2] == (byte) 0xFE)
                    || (data[i + 1] == (byte) 0xFE && data[i + 2] == (byte) 0xFF))) {
                i += 1;
            } else if (i + 1 < data.length && data[i] == 0 && data[i + 1] == 0) {
                i += 2;
            } else {
                int next = findId3Terminator(data, i, enc);
                if (next < data.length && hasNonNullBytes(data, next, data.length)) {
                    i = next;
                } else {
                    // Handle odd-byte-aligned 00 + BOM (e.g. truncated UTF-16 descriptor NUL)
                    int scanLimit = Math.min(data.length - 3, i + 96);
                    for (int k = i; k <= scanLimit; k++) {
                        if (data[k] == 0 && ((data[k + 1] == (byte) 0xFF && data[k + 2] == (byte) 0xFE)
                                || (data[k + 1] == (byte) 0xFE && data[k + 2] == (byte) 0xFF))) {
                            i = k + 1;
                            break;
                        }
                    }
                }
            }
        } else {
            if (data[i] == '[' || data[i] == '\n' || data[i] == '\r') {
                // Direct LRC/lyrics line without descriptor NUL
            } else if (data[i] == 0) {
                while (i < data.length && data[i] == 0 && i < 16) i++;
            } else {
                int next = findId3Terminator(data, i, enc);
                if (next < data.length && hasNonNullBytes(data, next, data.length)) {
                    String prefix = decodeSmartBytes(data, i, Math.max(i, next - 1), false);
                    if (prefix.length() <= 64 && !prefix.contains("\n") && !prefix.contains("\r")
                            && !LRC_SYNC_RE.matcher(prefix).find()) {
                        i = next;
                    }
                }
            }
        }
        if (i >= data.length) return "";
        return decodeId3Text(enc, data, i, data.length, true, hintedUtf16);
    }

    private static String parseSyltBytes(byte[] data) {
        if (data.length < 8) return "";
        int enc = data[0] & 0xFF;
        int tsFmt = data[4] & 0xFF;
        int i = findId3Terminator(data, 6, enc);
        StringBuilder sb = new StringBuilder();
        while (i < data.length) {
            int textEnd = findId3Terminator(data, i, enc);
            int termLen = (enc == 1 || enc == 2) ? 2 : 1;
            int sliceEnd = Math.max(i, textEnd - termLen);
            String txt = decodeId3Text(enc, data, i, sliceEnd, false, null).replace('\r', ' ').replace('\n', ' ').trim();
            i = textEnd;
            if (i + 4 > data.length) break;
            long rawTs = ((data[i] & 0xFFL) << 24) | ((data[i + 1] & 0xFFL) << 16)
                    | ((data[i + 2] & 0xFFL) << 8) | (data[i + 3] & 0xFFL);
            i += 4;
            long ms = tsFmt == 1 ? Math.round(rawTs * 26.122) : rawTs;
            if (!txt.isEmpty()) {
                long m = ms / 60000L;
                long s = (ms / 1000L) % 60L;
                long cs = (ms % 1000L) / 10L;
                sb.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]%s\n", m, s, cs, txt));
            }
        }
        return sb.toString();
    }

    private static String decodeId3Text(int enc, byte[] buf, int start, int end, boolean isLyrics, Charset fallbackUtf16) {
        if (start >= end) return "";
        int len = end - start;
        if (enc == 0) {
            return decodeSmartBytes(buf, start, end, isLyrics);
        }
        Charset cs;
        int off = start;
        if (enc == 1) {
            if (len >= 2 && buf[start] == (byte) 0xFF && buf[start + 1] == (byte) 0xFE) {
                cs = StandardCharsets.UTF_16LE;
                off += 2;
            } else if (len >= 2 && buf[start] == (byte) 0xFE && buf[start + 1] == (byte) 0xFF) {
                cs = StandardCharsets.UTF_16BE;
                off += 2;
            } else {
                int evenZeros = 0;
                int oddZeros = 0;
                for (int i = start; i + 1 < end; i += 2) {
                    if (buf[i] == 0 && buf[i + 1] != 0) evenZeros++;
                    if (buf[i + 1] == 0 && buf[i] != 0) oddZeros++;
                }
                if (evenZeros != oddZeros) {
                    cs = evenZeros > oddZeros ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
                } else {
                    cs = fallbackUtf16 != null ? fallbackUtf16 : StandardCharsets.UTF_16LE;
                }
            }
        } else if (enc == 2) {
            cs = StandardCharsets.UTF_16BE;
        } else {
            return decodeSmartBytes(buf, start, end, isLyrics);
        }
        String raw = new String(buf, off, end - off, cs);
        if (isLyrics) {
            return recoverMojibake(raw.replace("\0", "").replace("\uFEFF", "").trim());
        }
        int nul = raw.indexOf('\0');
        return recoverMojibake((nul >= 0 ? raw.substring(0, nul) : raw).replace("\uFEFF", "").trim());
    }

    private static void parseFlacStream(InputStream is, HeaderTagMeta out) throws IOException {
        out.parsed = true;
        byte[] hdr = new byte[4];
        while (readFully(is, hdr, 4)) {
            int first = hdr[0] & 0xFF;
            boolean isLast = (first & 0x80) != 0;
            int type = first & 0x7F;
            int len = ((hdr[1] & 0xFF) << 16) | ((hdr[2] & 0xFF) << 8) | (hdr[3] & 0xFF);
            if (type == 6) {
                out.hasCover = true;
                skipFully(is, len);
            } else if (type == 4 && len <= 1024 * 1024) {
                byte[] block = new byte[len];
                if (!readFully(is, block, len)) break;
                parseVorbisCommentBlock(block, 0, len, out);
            } else {
                skipFully(is, len);
            }
            if (isLast) break;
        }
    }

    private static void parseOggStream(byte[] head12, int nHead, InputStream is, HeaderTagMeta out) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(head12, 0, nHead);
        byte[] buf = new byte[16384];
        int total = nHead;
        int r;
        while (total < 524288 && (r = is.read(buf)) != -1) {
            bos.write(buf, 0, r);
            total += r;
        }
        byte[] data = bos.toByteArray();
        int idx = indexOfAscii(data, "OpusTags");
        if (idx >= 0) {
            out.parsed = true;
            parseVorbisCommentBlock(data, idx + 8, data.length, out);
            return;
        }
        byte[] vorbisSig = new byte[]{0x03, 'v', 'o', 'r', 'b', 'i', 's'};
        idx = indexOfBytes(data, vorbisSig);
        if (idx >= 0) {
            out.parsed = true;
            parseVorbisCommentBlock(data, idx + vorbisSig.length, data.length, out);
        }
    }

    private static void parseVorbisCommentBlock(byte[] block, int start, int limit, HeaderTagMeta out) {
        int p = start;
        if (p + 4 > limit) return;
        int vendorLen = readUint32LEInt(block, p);
        p += 4;
        if (vendorLen < 0 || p + vendorLen + 4 > limit) return;
        p += vendorLen;
        int count = readUint32LEInt(block, p);
        p += 4;
        for (int i = 0; i < count && p + 4 <= limit; i++) {
            int cLen = readUint32LEInt(block, p);
            p += 4;
            if (cLen <= 0 || p + cLen > limit) break;
            String entry = decodeSmartBytes(block, p, p + cLen);
            p += cLen;
            int eq = entry.indexOf('=');
            if (eq <= 0) continue;
            String k = entry.substring(0, eq).toUpperCase(Locale.ROOT);
            String v = entry.substring(eq + 1).trim();
            if ("TITLE".equals(k)) out.title = v;
            else if ("ARTIST".equals(k)) out.artist = v;
            else if ("ALBUM".equals(k)) out.album = v;
            else if ("LYRICS".equals(k) || "UNSYNCEDLYRICS".equals(k)
                    || "SYNCEDLYRICS".equals(k) || "SYNCED_LYRICS".equals(k)) {
                out.lyrics = pickBetterLyrics(out.lyrics, v);
            } else if ("METADATA_BLOCK_PICTURE".equals(k)) {
                out.hasCover = true;
            }
        }
    }

    private static void parseMp4Uri(ContentResolver cr, Uri uri, HeaderTagMeta out) {
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                    FileChannel ch = fis.getChannel();
                    long fileSize = ch.size();
                    long pos = 0;
                    ByteBuffer hdr = ByteBuffer.allocate(16);
                    while (pos + 8 <= fileSize) {
                        hdr.clear();
                        hdr.limit(8);
                        ch.position(pos);
                        while (hdr.hasRemaining()) {
                            if (ch.read(hdr) < 0) return;
                        }
                        hdr.flip();
                        long size = hdr.getInt() & 0xFFFFFFFFL;
                        byte[] typeBytes = new byte[4];
                        hdr.get(typeBytes);
                        String type = new String(typeBytes, StandardCharsets.ISO_8859_1);
                        int hdrLen = 8;
                        if (size == 1 && pos + 16 <= fileSize) {
                            hdr.clear();
                            hdr.limit(8);
                            while (hdr.hasRemaining()) {
                                if (ch.read(hdr) < 0) return;
                            }
                            hdr.flip();
                            size = hdr.getLong();
                            hdrLen = 16;
                        } else if (size == 0) {
                            size = fileSize - pos;
                        }
                        if (size < hdrLen) break;
                        if ("moov".equals(type) && size <= 8L * 1024 * 1024) {
                            out.parsed = true;
                            int bodyLen = (int) (size - hdrLen);
                            byte[] moov = new byte[bodyLen];
                            ByteBuffer bb = ByteBuffer.wrap(moov);
                            while (bb.hasRemaining()) {
                                if (ch.read(bb) < 0) break;
                            }
                            parseMp4Container(moov, 0, bb.position(), out);
                            return;
                        }
                        pos += size;
                    }
                    return;
                }
            }
        } catch (Exception ignored) {
        }

        // Stream fallback if ParcelFileDescriptor isn't seekable
        try (InputStream is = new BufferedInputStream(cr.openInputStream(uri), 16384)) {
            byte[] hdr = new byte[8];
            while (readFully(is, hdr, 8)) {
                long size = readUint32BEInt(hdr, 0) & 0xFFFFFFFFL;
                String type = new String(hdr, 4, 4, StandardCharsets.ISO_8859_1);
                if (size < 8) break;
                long bodyLen = size - 8;
                if ("moov".equals(type) && bodyLen <= 8L * 1024 * 1024) {
                    out.parsed = true;
                    byte[] moov = new byte[(int) bodyLen];
                    if (readFully(is, moov, (int) bodyLen)) {
                        parseMp4Container(moov, 0, moov.length, out);
                    }
                    return;
                }
                skipFully(is, bodyLen);
            }
        } catch (Exception ignored) {
        }
    }

    private static void parseMp4Container(byte[] buf, int start, int end, HeaderTagMeta out) {
        int pos = start;
        while (pos + 8 <= end) {
            long sizeL = readUint32BEInt(buf, pos) & 0xFFFFFFFFL;
            String type = new String(buf, pos + 4, 4, StandardCharsets.ISO_8859_1);
            if (sizeL < 8 || pos + sizeL > end) break;
            int innerEnd = (int) (pos + sizeL);
            if ("moov".equals(type) || "udta".equals(type) || "ilst".equals(type)) {
                parseMp4Container(buf, pos + 8, innerEnd, out);
            } else if ("meta".equals(type)) {
                if (pos + 12 <= innerEnd) {
                    String prevLyr = out.lyrics;
                    parseMp4Container(buf, pos + 12, innerEnd, out);
                    if (out.lyrics.equals(prevLyr) && !out.hasCover && pos + 8 < innerEnd) {
                        parseMp4Container(buf, pos + 8, innerEnd, out);
                    }
                }
            } else if ("\u00a9nam".equals(type) || "\u00a9ART".equals(type)
                    || "\u00a9alb".equals(type) || "\u00a9lyr".equals(type) || "covr".equals(type)) {
                int dPos = pos + 8;
                while (dPos + 16 <= innerEnd) {
                    long dSizeL = readUint32BEInt(buf, dPos) & 0xFFFFFFFFL;
                    String dType = new String(buf, dPos + 4, 4, StandardCharsets.ISO_8859_1);
                    if (dSizeL < 16 || dPos + dSizeL > innerEnd) break;
                    int dEnd = (int) (dPos + dSizeL);
                    if ("data".equals(dType)) {
                        if ("covr".equals(type)) {
                            if (dEnd > dPos + 16) out.hasCover = true;
                        } else {
                            boolean isLyr = "\u00a9lyr".equals(type);
                            String val = decodeSmartBytes(buf, dPos + 16, dEnd, isLyr);
                            if ("\u00a9nam".equals(type) && !val.isEmpty()) out.title = val;
                            else if ("\u00a9ART".equals(type) && !val.isEmpty()) out.artist = val;
                            else if ("\u00a9alb".equals(type) && !val.isEmpty()) out.album = val;
                            else if (isLyr && !val.isEmpty()) {
                                out.lyrics = pickBetterLyrics(out.lyrics, val);
                            }
                        }
                    }
                    dPos = dEnd;
                }
            } else if ("----".equals(type)) {
                int dPos = pos + 8;
                String atomName = "";
                String atomData = "";
                while (dPos + 8 <= innerEnd) {
                    long dSizeL = readUint32BEInt(buf, dPos) & 0xFFFFFFFFL;
                    String dType = new String(buf, dPos + 4, 4, StandardCharsets.ISO_8859_1);
                    if (dSizeL < 8 || dPos + dSizeL > innerEnd) break;
                    int dEnd = (int) (dPos + dSizeL);
                    if ("name".equals(dType) && dEnd > dPos + 12) {
                        atomName = new String(buf, dPos + 12, dEnd - (dPos + 12), StandardCharsets.UTF_8).trim().toUpperCase(Locale.ROOT);
                    } else if ("data".equals(dType) && dEnd > dPos + 16) {
                        atomData = decodeSmartBytes(buf, dPos + 16, dEnd, true);
                    }
                    dPos = dEnd;
                }
                if (!atomData.isEmpty() && (atomName.contains("LYRIC") || "LRC".equals(atomName))) {
                    out.lyrics = pickBetterLyrics(out.lyrics, atomData);
                }
            }
            pos = innerEnd;
        }
    }

    private static byte[] undoUnsync(byte[] bytes) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(bytes.length);
        for (int i = 0; i < bytes.length; i++) {
            bos.write(bytes[i]);
            if (bytes[i] == (byte) 0xFF && i + 1 < bytes.length && bytes[i + 1] == 0x00) {
                i++;
            }
        }
        return bos.toByteArray();
    }

    private static int readSynchsafe(byte[] b, int off) {
        return ((b[off] & 0x7F) << 21) | ((b[off + 1] & 0x7F) << 14) | ((b[off + 2] & 0x7F) << 7) | (b[off + 3] & 0x7F);
    }

    private static int readUint32BEInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static int readUint32LEInt(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static int readUpTo(InputStream is, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int r = is.read(buf, off + total, len - total);
            if (r < 0) break;
            total += r;
        }
        return total;
    }

    private static boolean readFully(InputStream is, byte[] buf, int len) throws IOException {
        return readUpTo(is, buf, 0, len) == len;
    }

    private static void skipFully(InputStream is, long n) throws IOException {
        long rem = n;
        byte[] tmp = null;
        while (rem > 0) {
            long skipped = is.skip(rem);
            if (skipped <= 0) {
                if (tmp == null) tmp = new byte[4096];
                int r = is.read(tmp, 0, (int) Math.min(tmp.length, rem));
                if (r < 0) throw new EOFException();
                rem -= r;
            } else {
                rem -= skipped;
            }
        }
    }

    private static int indexOfAscii(byte[] haystack, String needle) {
        return indexOfBytes(haystack, needle.getBytes(StandardCharsets.US_ASCII));
    }

    private static int indexOfBytes(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static void loadMediaStoreCache(
            ContentResolver cr,
            Map<String, MediaMeta> byNameSize,
            Map<String, MediaMeta> byName
    ) {
        String[] proj = new String[]{
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION
        };
        try (Cursor c = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, null, null, null)) {
            if (c == null) return;
            int idxName = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME);
            int idxSize = c.getColumnIndex(MediaStore.Audio.Media.SIZE);
            int idxTitle = c.getColumnIndex(MediaStore.Audio.Media.TITLE);
            int idxArtist = c.getColumnIndex(MediaStore.Audio.Media.ARTIST);
            int idxAlbum = c.getColumnIndex(MediaStore.Audio.Media.ALBUM);
            int idxDur = c.getColumnIndex(MediaStore.Audio.Media.DURATION);

            while (c.moveToNext()) {
                String name = idxName >= 0 ? c.getString(idxName) : null;
                if (name == null || name.isEmpty()) continue;
                long size = (idxSize >= 0 && !c.isNull(idxSize)) ? c.getLong(idxSize) : -1L;
                String title = idxTitle >= 0 ? safeTrim(c.getString(idxTitle)) : "";
                String artist = idxArtist >= 0 ? safeTrim(c.getString(idxArtist)) : "";
                String album = idxAlbum >= 0 ? safeTrim(c.getString(idxAlbum)) : "";
                long dur = (idxDur >= 0 && !c.isNull(idxDur)) ? c.getLong(idxDur) : 0L;
                if ("<unknown>".equalsIgnoreCase(artist)) artist = "";
                if ("<unknown>".equalsIgnoreCase(album)) album = "";
                MediaMeta meta = new MediaMeta(title, artist, album, dur);
                String lower = name.toLowerCase(Locale.ROOT);
                byName.putIfAbsent(lower, meta);
                if (size > 0) byNameSize.putIfAbsent(lower + "_" + size, meta);
            }
        } catch (Exception ignored) {
        }
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String readSmallText(ContentResolver cr, Uri uri) {
        try (InputStream is = new BufferedInputStream(cr.openInputStream(uri))) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            int total = 0;
            while ((r = is.read(buf)) != -1 && total < 262144) {
                bos.write(buf, 0, r);
                total += r;
            }
            return bos.toString("UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }

    private static class HeaderTagMeta {
        boolean parsed = false;
        String title = "";
        String artist = "";
        String album = "";
        String lyrics = "";
        boolean hasCover = false;
    }

    private static class MediaMeta {
        final String title;
        final String artist;
        final String album;
        final long durationMs;

        MediaMeta(String title, String artist, String album, long durationMs) {
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.durationMs = durationMs;
        }
    }

    private static class ScannedAudio {
        final Uri uri;
        final String name;
        final String path;
        final long mtime;
        final long size;

        ScannedAudio(Uri uri, String name, String path, long mtime, long size) {
            this.uri = uri;
            this.name = name;
            this.path = path;
            this.mtime = mtime;
            this.size = size;
        }
    }
}
