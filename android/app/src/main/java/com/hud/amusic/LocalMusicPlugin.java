package com.hud.amusic;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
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

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "LocalMusic")
public class LocalMusicPlugin extends Plugin {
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

    @Override
    public void load() {
        super.load();
        startLocalHttpServer();
    }

    @Override
    protected void handleOnDestroy() {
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
        if (serverRunning && serverPort > 0) return;
        try {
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
        try (Socket s = socket;
             BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
             OutputStream out = s.getOutputStream()) {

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
                        "Access-Control-Allow-Headers: Range\r\n" +
                        "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                out.write(hdr);
                out.flush();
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

    private void serveAudioStream(OutputStream out, String method, Uri uri, String rangeHeader) throws IOException {
        ContentResolver cr = getContext().getContentResolver();
        long totalLen = querySize(cr, uri);
        String mime = cr.getType(uri);
        if (mime == null || mime.isEmpty()) mime = "audio/mpeg";

        if (totalLen <= 0) {
            byte[] allBytes = readAllBytes(cr, uri);
            if (allBytes == null) {
                writeStatus(out, "404 Not Found");
                return;
            }
            totalLen = allBytes.length;
            long[] range = parseRange(rangeHeader, totalLen);
            long start = range[0];
            long end = range[1];
            long len = end - start + 1;
            String status = rangeHeader != null ? "206 Partial Content" : "200 OK";
            StringBuilder hdr = new StringBuilder();
            hdr.append("HTTP/1.1 ").append(status).append("\r\n");
            hdr.append("Content-Type: ").append(mime).append("\r\n");
            hdr.append("Accept-Ranges: bytes\r\n");
            hdr.append("Content-Length: ").append(len).append("\r\n");
            if (rangeHeader != null) {
                hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(totalLen).append("\r\n");
            }
            hdr.append("Access-Control-Allow-Origin: *\r\n");
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            if (!"HEAD".equals(method)) {
                out.write(allBytes, (int) start, (int) len);
            }
            out.flush();
            return;
        }

        long[] range = parseRange(rangeHeader, totalLen);
        long start = range[0];
        long end = range[1];
        long len = end - start + 1;
        String status = rangeHeader != null ? "206 Partial Content" : "200 OK";

        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(status).append("\r\n");
        hdr.append("Content-Type: ").append(mime).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Content-Length: ").append(len).append("\r\n");
        if (rangeHeader != null) {
            hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(totalLen).append("\r\n");
        }
        hdr.append("Access-Control-Allow-Origin: *\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));

        if (!"HEAD".equals(method)) {
            try (InputStream is = cr.openInputStream(uri)) {
                if (is != null) {
                    long toSkip = start;
                    while (toSkip > 0) {
                        long skipped = is.skip(toSkip);
                        if (skipped <= 0) {
                            if (is.read() == -1) break;
                            toSkip--;
                        } else {
                            toSkip -= skipped;
                        }
                    }
                    byte[] buf = new byte[16384];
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
        out.flush();
    }

    private static long[] parseRange(String rangeHeader, long totalLen) {
        long start = 0;
        long end = Math.max(0, totalLen - 1);
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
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
                OutputStream os = null;
                try {
                    try {
                        os = getContext().getContentResolver().openOutputStream(Uri.parse(uriStr), "wt");
                    } catch (Exception ignored) {
                        os = getContext().getContentResolver().openOutputStream(Uri.parse(uriStr), "w");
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
                call.resolve();
            } catch (Exception e) {
                call.reject("WRITE_FAILED: " + e.getMessage());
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
                        String base = fullPath.substring(0, fullPath.length() - 4);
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

                String title = "";
                String artist = "";
                String album = "";
                long durationMs = 0L;
                // Covers load lazily via /cover?uri=... on demand to keep folder scan instant
                boolean hasCover = true;

                if (cached != null) {
                    title = cached.title;
                    artist = cached.artist;
                    album = cached.album;
                    durationMs = cached.durationMs;
                } else {
                    try {
                        if (mmr == null) mmr = new MediaMetadataRetriever();
                        mmr.setDataSource(getContext(), item.uri);
                        String t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                        String a = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                        String b = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                        String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if (t != null) title = t.trim();
                        if (a != null) artist = a.trim();
                        if (b != null) album = b.trim();
                        if (d != null) {
                            try {
                                durationMs = Long.parseLong(d.trim());
                            } catch (NumberFormatException ignored) {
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

                if ((i + 1) % 50 == 0 || i + 1 == total) {
                    JSObject prog = new JSObject();
                    prog.put("scanned", i + 1);
                    prog.put("total", total);
                    notifyListeners("scanProgress", prog);
                }

                String base = item.path.contains(".")
                        ? item.path.substring(0, item.path.lastIndexOf('.'))
                        : item.path;
                String lrcText = "";
                Uri lrcUri = lrcs.get(base);
                if (lrcUri != null) {
                    lrcText = readSmallText(cr, lrcUri);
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
