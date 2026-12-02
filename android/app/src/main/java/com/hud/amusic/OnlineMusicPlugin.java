package com.hud.amusic;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@CapacitorPlugin(name = "OnlineMusic")
public class OnlineMusicPlugin extends Plugin {
    private static final String UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36";
    private static final String UA_ANDROID_VR = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";

    private static final String ZING_API_KEY = "X5BM3w8N7MKozC0B85o4KMlzLZKhV00y";
    private static final String ZING_SECRET = "acOrvUS15XRW2o9JksiK1KgQ6Vbds8ZW";
    private static final String ZING_VERSION = "1.22.4";
    private volatile String cachedZingCookies = "";
    private volatile long cachedZingCookiesAt = 0L;

    private static final ExecutorService pool = Executors.newCachedThreadPool();
    private static final long SERVICE_CACHE_TTL_MS = 240_000L;

    public static class OnlinePlaylistEntry {
        public String id = "";
        public String source = "";
        public String externalId = "";
        public String title = "";
        public String subtitle = "";
        public String artworkUrl = "";
    }

    public static class OnlineExploreBundle {
        public final List<AutoBridge.TrackEntry> charts = new ArrayList<>();
        public final List<OnlinePlaylistEntry> playlists = new ArrayList<>();
    }

    private static class CachedExplore {
        final long atMs;
        final OnlineExploreBundle data;
        CachedExplore(long atMs, OnlineExploreBundle data) {
            this.atMs = atMs;
            this.data = data;
        }
    }

    private static class CachedTracks {
        final long atMs;
        final List<AutoBridge.TrackEntry> list;
        CachedTracks(long atMs, List<AutoBridge.TrackEntry> list) {
            this.atMs = atMs;
            this.list = list;
        }
    }

    private static final Map<String, CachedExplore> SERVICE_EXPLORE_CACHE = Collections.synchronizedMap(new HashMap<>());
    private static final Map<String, CachedTracks> SERVICE_PLAYLIST_CACHE = Collections.synchronizedMap(new HashMap<>());
    private static final Map<String, CachedTracks> SERVICE_SEARCH_CACHE = Collections.synchronizedMap(new HashMap<>());

    @Override
    protected void handleOnDestroy() {
        super.handleOnDestroy();
    }

    @PluginMethod
    public void search(PluginCall call) {
        String source = call.getString("source", "all");
        String query = call.getString("query", "").trim();
        if (query.isEmpty()) {
            JSObject ret = new JSObject();
            ret.put("results", new JSArray());
            call.resolve(ret);
            return;
        }
        pool.execute(() -> {
            try {
                List<Callable<List<JSObject>>> tasks = new ArrayList<>();
                if ("all".equals(source) || "ytmusic".equals(source)) {
                    tasks.add(() -> searchYouTubeMusic(query));
                }
                if ("all".equals(source) || "zingmp3".equals(source)) {
                    tasks.add(() -> searchZingMp3(query));
                }
                if ("all".equals(source) || "nhaccuatui".equals(source)) {
                    tasks.add(() -> searchNhacCuaTui(query));
                }

                List<Future<List<JSObject>>> futures = pool.invokeAll(tasks);
                List<List<JSObject>> buckets = new ArrayList<>();
                for (Future<List<JSObject>> f : futures) {
                    try {
                        buckets.add(f.get());
                    } catch (Exception e) {
                        buckets.add(Collections.emptyList());
                    }
                }

                JSArray combined = new JSArray();
                if (buckets.size() == 1) {
                    for (JSObject o : buckets.get(0)) combined.put(o);
                } else {
                    int maxLen = 0;
                    for (List<JSObject> b : buckets) maxLen = Math.max(maxLen, b.size());
                    for (int i = 0; i < maxLen; i++) {
                        for (List<JSObject> b : buckets) {
                            if (i < b.size()) combined.put(b.get(i));
                        }
                    }
                }

                JSObject ret = new JSObject();
                ret.put("results", combined);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("SEARCH_ERR: " + e.getMessage());
            }
        });
    }

    private static class ExploreData {
        final List<JSObject> charts = new ArrayList<>();
        final List<JSObject> playlists = new ArrayList<>();
    }

    @PluginMethod
    public void explore(PluginCall call) {
        final String source = call.getString("source", "all");
        pool.execute(() -> {
            try {
                List<Callable<ExploreData>> tasks = new ArrayList<>();
                if ("all".equals(source) || "ytmusic".equals(source)) {
                    tasks.add(this::exploreYouTubeMusic);
                }
                if ("all".equals(source) || "zingmp3".equals(source)) {
                    tasks.add(this::exploreZingMp3);
                }
                if ("all".equals(source) || "nhaccuatui".equals(source)) {
                    tasks.add(this::exploreNhacCuaTui);
                }

                List<Future<ExploreData>> futures = pool.invokeAll(tasks);
                List<List<JSObject>> chartBuckets = new ArrayList<>();
                List<List<JSObject>> plBuckets = new ArrayList<>();
                for (Future<ExploreData> f : futures) {
                    try {
                        ExploreData ed = f.get();
                        if (ed != null) {
                            if (!ed.charts.isEmpty()) chartBuckets.add(ed.charts);
                            if (!ed.playlists.isEmpty()) plBuckets.add(ed.playlists);
                        }
                    } catch (Exception ignored) {
                    }
                }

                JSArray chartsArr = new JSArray();
                int maxC = 0;
                for (List<JSObject> b : chartBuckets) maxC = Math.max(maxC, b.size());
                for (int i = 0; i < maxC && chartsArr.length() < 40; i++) {
                    for (List<JSObject> b : chartBuckets) {
                        if (i < b.size()) chartsArr.put(b.get(i));
                    }
                }

                JSArray plsArr = new JSArray();
                int maxP = 0;
                for (List<JSObject> b : plBuckets) maxP = Math.max(maxP, b.size());
                for (int i = 0; i < maxP && plsArr.length() < 24; i++) {
                    for (List<JSObject> b : plBuckets) {
                        if (i < b.size()) plsArr.put(b.get(i));
                    }
                }

                JSObject ret = new JSObject();
                ret.put("charts", chartsArr);
                ret.put("playlists", plsArr);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("EXPLORE_ERR: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void playlistTracks(PluginCall call) {
        final String source = call.getString("source", "");
        final String id = call.getString("id", "").trim();
        if (id.isEmpty()) {
            JSObject ret = new JSObject();
            ret.put("results", new JSArray());
            call.resolve(ret);
            return;
        }
        pool.execute(() -> {
            try {
                List<JSObject> list;
                if ("ytmusic".equals(source)) {
                    list = fetchYouTubeMusicPlaylistTracks(id);
                } else if ("zingmp3".equals(source)) {
                    list = fetchZingPlaylistTracks(id);
                } else if ("nhaccuatui".equals(source)) {
                    list = fetchNctPlaylistTracks(id);
                } else {
                    list = Collections.emptyList();
                }
                JSArray arr = new JSArray();
                for (JSObject item : list) arr.put(item);
                JSObject ret = new JSObject();
                ret.put("results", arr);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("PLAYLIST_ERR: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void resolve(PluginCall call) {
        String source = call.getString("source", "");
        String id = call.getString("id", "");
        String title = call.getString("title", "");
        String artist = call.getString("artist", "");
        String quality = call.getString("quality", "320");
        if (id.isEmpty()) {
            call.reject("MISSING_ID");
            return;
        }
        pool.execute(() -> {
            try {
                JSObject resolved = resolveTrackInternal(source, id, title, artist, quality);
                if (resolved == null || resolved.getString("streamUrl", "").isEmpty()) {
                    call.reject("NO_STREAM");
                    return;
                }
                call.resolve(resolved);
            } catch (Exception e) {
                call.reject("RESOLVE_ERR: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void downloadTrack(PluginCall call) {
        String source = call.getString("source", "");
        String id = call.getString("id", "");
        String title = call.getString("title", "Unknown Track");
        String artist = call.getString("artist", "Unknown Artist");
        String album = call.getString("album", "Amusic Online");
        String artworkUrl = call.getString("artworkUrl", "");
        String lyricsText = call.getString("lyricsText", "");
        String streamUrl = call.getString("streamUrl", "");
        String uaHint = call.getString("userAgent", "");
        String mimeHint = call.getString("mimeType", "");
        String quality = call.getString("quality", "320");
        String fileBaseName = call.getString("fileBaseName", "");

        pool.execute(() -> {
            try {
                String finalStream = streamUrl;
                String finalLyrics = lyricsText;
                String finalMime = mimeHint;
                String finalUa = uaHint;

                if (finalStream == null || finalStream.isEmpty()) {
                    JSObject res = resolveTrackInternal(source, id, title, artist, quality);
                    if (res != null) {
                        finalStream = res.getString("streamUrl", "");
                        if (finalLyrics == null || finalLyrics.isEmpty()) {
                            finalLyrics = res.getString("lyricsText", "");
                        }
                        if (finalMime == null || finalMime.isEmpty()) {
                            finalMime = res.getString("mimeType", "");
                        }
                        if (finalUa == null || finalUa.isEmpty()) {
                            finalUa = res.getString("userAgent", "");
                        }
                    }
                }
                if (finalStream == null || finalStream.isEmpty()) {
                    call.reject("NO_STREAM_URL");
                    return;
                }

                byte[] audioBytes = downloadUrlBytes(finalStream, finalUa.isEmpty() ? UA_DESKTOP : finalUa, source);
                if (audioBytes == null || audioBytes.length < 4096) {
                    call.reject("DOWNLOAD_EMPTY");
                    return;
                }

                boolean isMp4 = (audioBytes.length > 8 && audioBytes[4] == 'f' && audioBytes[5] == 't' && audioBytes[6] == 'y' && audioBytes[7] == 'p')
                        || (finalMime != null && finalMime.contains("mp4"));
                boolean isWebm = (audioBytes.length > 4 && (audioBytes[0] & 0xFF) == 0x1A && (audioBytes[1] & 0xFF) == 0x45)
                        || (finalMime != null && finalMime.contains("webm"));
                String ext = isMp4 ? "m4a" : (isWebm ? "webm" : "mp3");
                String mime = isMp4 ? "audio/mp4" : (isWebm ? "audio/webm" : "audio/mpeg");

                String baseSrc = (fileBaseName != null && !fileBaseName.trim().isEmpty())
                        ? fileBaseName.trim()
                        : (title + (artist != null && !artist.trim().isEmpty() ? (" - " + artist.trim()) : ""));
                String cleanBase = sanitizeFilename(baseSrc);
                if (cleanBase.isEmpty()) cleanBase = "amusic_" + System.currentTimeMillis();
                String fileName = cleanBase + "." + ext;

                byte[] coverBytes = null;
                String coverMime = "image/jpeg";
                if (artworkUrl != null && artworkUrl.startsWith("http")) {
                    byte[] rawCover = downloadUrlBytes(artworkUrl, UA_DESKTOP, source);
                    if (rawCover != null && rawCover.length >= 64) {
                        if (isPngBytes(rawCover)) {
                            coverBytes = rawCover;
                            coverMime = "image/png";
                        } else if (isJpegBytes(rawCover)) {
                            coverBytes = rawCover;
                            coverMime = "image/jpeg";
                        } else {
                            // Convert WebP or other image formats to standard JPEG for ID3/MP4 compatibility
                            byte[] jpg = transcodeToJpeg(rawCover);
                            if (jpg != null && jpg.length >= 64) {
                                coverBytes = jpg;
                                coverMime = "image/jpeg";
                            }
                        }
                    }
                }

                if ("mp3".equals(ext)) {
                    audioBytes = embedMp3Id3Tags(audioBytes, title, artist, album, finalLyrics, coverBytes, coverMime);
                } else if ("m4a".equals(ext)) {
                    audioBytes = embedMp4Tags(audioBytes, title, artist, album, finalLyrics, coverBytes, coverMime);
                }

                Uri savedUri = saveAudioFile(fileName, mime, audioBytes, title, artist, album);
                if (savedUri == null) {
                    call.reject("SAVE_FAILED");
                    return;
                }

                JSObject ret = new JSObject();
                ret.put("uri", savedUri.toString());
                ret.put("name", fileName);
                ret.put("path", "/Music/" + fileName);
                ret.put("mimeType", mime);
                ret.put("lrcText", finalLyrics == null ? "" : finalLyrics);
                ret.put("artworkUrl", artworkUrl == null ? "" : artworkUrl);
                ret.put("hasCover", coverBytes != null && coverBytes.length > 0);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("DOWNLOAD_ERR: " + e.getMessage());
            }
        });
    }

    private Uri saveAudioFile(
            String fileName,
            String mime,
            byte[] audioBytes,
            String title,
            String artist,
            String album
    ) {
        Context ctx = getContext();
        ContentResolver cr = ctx.getContentResolver();

        // 1) Save directly to the device Music folder via MediaStore Audio on Android 10+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Audio.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Audio.Media.TITLE, title);
                cv.put(MediaStore.Audio.Media.ARTIST, artist);
                cv.put(MediaStore.Audio.Media.ALBUM, album);
                cv.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC);
                cv.put(MediaStore.Audio.Media.IS_MUSIC, 1);
                cv.put(MediaStore.Audio.Media.IS_PENDING, 1);

                Uri itemUri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                if (itemUri != null) {
                    try (OutputStream os = cr.openOutputStream(itemUri)) {
                        if (os != null) {
                            os.write(audioBytes);
                            os.flush();
                        }
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Audio.Media.IS_PENDING, 0);
                    cr.update(itemUri, done, null, null);
                    return itemUri;
                }
            } catch (Exception ignored) {
            }
        }

        // 2) Direct public Music folder write (Android 9 and below, or if legacy storage permission granted)
        try {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(audioBytes);
                fos.flush();
            }
            return Uri.fromFile(f);
        } catch (Exception ignored) {
        }

        // 3) Fallback: save into user-selected SAF folder if direct Music access failed
        SharedPreferences prefs = ctx.getSharedPreferences("amusic_local_prefs", Context.MODE_PRIVATE);
        Set<String> trees = prefs.getStringSet("tree_uris", new HashSet<>());
        if (trees != null && !trees.isEmpty()) {
            for (String tStr : trees) {
                try {
                    Uri treeUri = Uri.parse(tStr);
                    String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                    Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId);
                    Uri fileUri = DocumentsContract.createDocument(cr, parentDocUri, mime, fileName);
                    if (fileUri != null) {
                        try (OutputStream os = cr.openOutputStream(fileUri)) {
                            if (os != null) {
                                os.write(audioBytes);
                                os.flush();
                            }
                        }
                        return fileUri;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    // ==================== EMBEDDED TAG WRITERS (ID3v2.3 & MP4/M4A) ====================

    private static boolean isJpegBytes(byte[] b) {
        return b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
    }

    private static boolean isPngBytes(byte[] b) {
        return b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    private static byte[] transcodeToJpeg(byte[] raw) {
        try {
            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bmp == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, bos);
            bmp.recycle();
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] embedMp3Id3Tags(
            byte[] audioBytes,
            String title,
            String artist,
            String album,
            String lyrics,
            byte[] cover,
            String coverMime
    ) {
        try {
            int audioOffset = 0;
            if (audioBytes.length >= 10 && audioBytes[0] == 'I' && audioBytes[1] == 'D' && audioBytes[2] == '3') {
                int tagSize = ((audioBytes[6] & 0x7F) << 21)
                        | ((audioBytes[7] & 0x7F) << 14)
                        | ((audioBytes[8] & 0x7F) << 7)
                        | (audioBytes[9] & 0x7F);
                int footer = (audioBytes[5] & 0x10) != 0 ? 10 : 0;
                int skip = 10 + tagSize + footer;
                if (skip > 10 && skip <= audioBytes.length) {
                    audioOffset = skip;
                }
            }

            ByteArrayOutputStream frames = new ByteArrayOutputStream();
            writeId3TextFrame(frames, "TIT2", title);
            writeId3TextFrame(frames, "TPE1", artist);
            writeId3TextFrame(frames, "TALB", album);
            writeId3UsltFrame(frames, lyrics);
            writeId3ApicFrame(frames, cover, coverMime);

            byte[] frameBytes = frames.toByteArray();
            if (frameBytes.length == 0) return audioBytes;

            int bodyLen = frameBytes.length;
            byte[] header = new byte[10];
            header[0] = 'I';
            header[1] = 'D';
            header[2] = '3';
            header[3] = 3; // ID3v2.3
            header[4] = 0;
            header[5] = 0;
            header[6] = (byte) ((bodyLen >> 21) & 0x7F);
            header[7] = (byte) ((bodyLen >> 14) & 0x7F);
            header[8] = (byte) ((bodyLen >> 7) & 0x7F);
            header[9] = (byte) (bodyLen & 0x7F);

            int audioLen = audioBytes.length - audioOffset;
            byte[] out = new byte[10 + bodyLen + audioLen];
            System.arraycopy(header, 0, out, 0, 10);
            System.arraycopy(frameBytes, 0, out, 10, bodyLen);
            System.arraycopy(audioBytes, audioOffset, out, 10 + bodyLen, audioLen);
            return out;
        } catch (Exception e) {
            return audioBytes;
        }
    }

    private static void writeId3TextFrame(ByteArrayOutputStream out, String id, String value) throws Exception {
        if (value == null || value.trim().isEmpty()) return;
        byte[] textBytes = value.trim().getBytes(StandardCharsets.UTF_16LE);
        int payloadLen = 1 + 2 + textBytes.length; // enc(1) + BOM(2) + text
        out.write(id.getBytes(StandardCharsets.US_ASCII));
        writeInt32BE(out, payloadLen);
        out.write(0);
        out.write(0);
        out.write(1); // UTF-16 with BOM
        out.write(0xFF);
        out.write(0xFE);
        out.write(textBytes);
    }

    private static void writeId3UsltFrame(ByteArrayOutputStream out, String lyrics) throws Exception {
        if (lyrics == null || lyrics.trim().isEmpty()) return;
        byte[] textBytes = lyrics.trim().getBytes(StandardCharsets.UTF_16LE);
        int payloadLen = 1 + 3 + 2 + 2 + textBytes.length; // enc(1) + lang(3) + desc_null(2) + BOM(2) + text
        out.write("USLT".getBytes(StandardCharsets.US_ASCII));
        writeInt32BE(out, payloadLen);
        out.write(0);
        out.write(0);
        out.write(1); // UTF-16 with BOM
        out.write('e');
        out.write('n');
        out.write('g');
        out.write(0);
        out.write(0);
        out.write(0xFF);
        out.write(0xFE);
        out.write(textBytes);
    }

    private static void writeId3ApicFrame(ByteArrayOutputStream out, byte[] cover, String mime) throws Exception {
        if (cover == null || cover.length == 0) return;
        byte[] mimeBytes = (mime != null && !mime.isEmpty() ? mime : "image/jpeg").getBytes(StandardCharsets.US_ASCII);
        int payloadLen = 1 + mimeBytes.length + 1 + 1 + 1 + cover.length;
        out.write("APIC".getBytes(StandardCharsets.US_ASCII));
        writeInt32BE(out, payloadLen);
        out.write(0);
        out.write(0);
        out.write(0); // ISO-8859-1 for mime/desc
        out.write(mimeBytes);
        out.write(0);
        out.write(3); // Front cover
        out.write(0); // Empty description
        out.write(cover);
    }

    private static void writeInt32BE(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static byte[] embedMp4Tags(
            byte[] src,
            String title,
            String artist,
            String album,
            String lyrics,
            byte[] cover,
            String coverMime
    ) {
        try {
            ByteArrayOutputStream ilstItems = new ByteArrayOutputStream();
            writeMp4TextItem(ilstItems, "\u00a9nam", title);
            writeMp4TextItem(ilstItems, "\u00a9ART", artist);
            writeMp4TextItem(ilstItems, "\u00a9alb", album);
            writeMp4TextItem(ilstItems, "\u00a9lyr", lyrics);
            writeMp4CoverItem(ilstItems, cover, coverMime);
            byte[] ilstContent = ilstItems.toByteArray();
            if (ilstContent.length == 0) return src;

            // Find top-level moov and sidx/mdat/moof layout
            int moovStart = -1;
            int moovEnd = -1;
            boolean hasDataAfterMoov = false;
            List<int[]> sidxBeforeMoov = new ArrayList<>();

            int pos = 0;
            while (pos + 8 <= src.length) {
                long boxSize = readUint32BE(src, pos);
                String type = new String(src, pos + 4, 4, StandardCharsets.ISO_8859_1);
                if (boxSize == 1 || boxSize == 0) return src; // avoid 64-bit / unbounded top-level boxes
                if (boxSize < 8 || pos + boxSize > src.length) break;
                int end = (int) (pos + boxSize);
                if ("moov".equals(type) && moovStart < 0) {
                    moovStart = pos;
                    moovEnd = end;
                } else if ("sidx".equals(type) && moovStart < 0) {
                    sidxBeforeMoov.add(new int[]{pos, end});
                } else if (("mdat".equals(type) || "moof".equals(type)) && moovStart >= 0) {
                    hasDataAfterMoov = true;
                }
                pos = end;
            }
            if (moovStart < 0 || moovEnd <= moovStart + 8) return src;

            // Preserve all non-udta children of moov, and any non-meta children inside existing udta
            ByteArrayOutputStream moovOthers = new ByteArrayOutputStream();
            ByteArrayOutputStream udtaOthers = new ByteArrayOutputStream();
            int cPos = moovStart + 8;
            while (cPos + 8 <= moovEnd) {
                long cSize = readUint32BE(src, cPos);
                String cType = new String(src, cPos + 4, 4, StandardCharsets.ISO_8859_1);
                if (cSize < 8 || cPos + cSize > moovEnd) break;
                int cEnd = (int) (cPos + cSize);
                if ("udta".equals(cType)) {
                    int uPos = cPos + 8;
                    while (uPos + 8 <= cEnd) {
                        long uSize = readUint32BE(src, uPos);
                        String uType = new String(src, uPos + 4, 4, StandardCharsets.ISO_8859_1);
                        if (uSize < 8 || uPos + uSize > cEnd) break;
                        int uEnd = (int) (uPos + uSize);
                        if (!"meta".equals(uType)) {
                            udtaOthers.write(src, uPos, uEnd - uPos);
                        }
                        uPos = uEnd;
                    }
                } else {
                    moovOthers.write(src, cPos, cEnd - cPos);
                }
                cPos = cEnd;
            }

            byte[] ilstBox = wrapMp4Box("ilst", ilstContent);
            byte[] hdlrBox = makeMp4HdlrBox();
            ByteArrayOutputStream metaPayload = new ByteArrayOutputStream();
            metaPayload.write(new byte[]{0, 0, 0, 0}); // version + flags
            metaPayload.write(hdlrBox);
            metaPayload.write(ilstBox);
            byte[] metaBox = wrapMp4Box("meta", metaPayload.toByteArray());

            ByteArrayOutputStream udtaPayload = new ByteArrayOutputStream();
            udtaPayload.write(udtaOthers.toByteArray());
            udtaPayload.write(metaBox);
            byte[] udtaBox = wrapMp4Box("udta", udtaPayload.toByteArray());

            ByteArrayOutputStream newMoovPayload = new ByteArrayOutputStream();
            newMoovPayload.write(moovOthers.toByteArray());
            newMoovPayload.write(udtaBox);
            byte[] newMoov = wrapMp4Box("moov", newMoovPayload.toByteArray());

            int oldMoovSize = moovEnd - moovStart;
            int newMoovSize = newMoov.length;
            int delta = newMoovSize - oldMoovSize;

            if (delta != 0 && hasDataAfterMoov) {
                shiftMoovChunkOffsets(newMoov, 8, newMoov.length, moovEnd, delta);
            }

            int tailLen = src.length - moovEnd;
            byte[] out = new byte[moovStart + newMoovSize + tailLen];
            System.arraycopy(src, 0, out, 0, moovStart);
            System.arraycopy(newMoov, 0, out, moovStart, newMoovSize);
            System.arraycopy(src, moovEnd, out, moovStart + newMoovSize, tailLen);

            if (delta != 0) {
                for (int[] sidx : sidxBeforeMoov) {
                    int sStart = sidx[0];
                    int sEnd = sidx[1];
                    if (sStart + 28 <= sEnd) {
                        int ver = out[sStart + 8] & 0xFF;
                        if (ver == 0 && sStart + 28 <= sEnd) {
                            long fo = readUint32BE(out, sStart + 24);
                            writeUint32BE(out, sStart + 24, fo + delta);
                        } else if (ver == 1 && sStart + 36 <= sEnd) {
                            long fo = readUint64BE(out, sStart + 28);
                            writeUint64BE(out, sStart + 28, fo + delta);
                        }
                    }
                }
                if (hasDataAfterMoov) {
                    shiftMoofBaseOffsets(out, moovStart + newMoovSize, out.length, moovEnd, delta);
                }
            }
            return out;
        } catch (Exception e) {
            return src;
        }
    }

    private static void writeMp4TextItem(ByteArrayOutputStream ilst, String atomName, String value) throws Exception {
        if (value == null || value.trim().isEmpty()) return;
        byte[] txt = value.trim().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream dataPayload = new ByteArrayOutputStream();
        dataPayload.write(new byte[]{0, 0, 0, 1}); // type = UTF-8 text
        dataPayload.write(new byte[]{0, 0, 0, 0}); // reserved
        dataPayload.write(txt);
        byte[] dataBox = wrapMp4Box("data", dataPayload.toByteArray());
        ilst.write(wrapMp4Box(atomName, dataBox));
    }

    private static void writeMp4CoverItem(ByteArrayOutputStream ilst, byte[] cover, String mime) throws Exception {
        if (cover == null || cover.length == 0) return;
        byte typeCode = "image/png".equals(mime) ? (byte) 14 : (byte) 13;
        ByteArrayOutputStream dataPayload = new ByteArrayOutputStream();
        dataPayload.write(new byte[]{0, 0, 0, typeCode});
        dataPayload.write(new byte[]{0, 0, 0, 0});
        dataPayload.write(cover);
        byte[] dataBox = wrapMp4Box("data", dataPayload.toByteArray());
        ilst.write(wrapMp4Box("covr", dataBox));
    }

    private static byte[] wrapMp4Box(String type, byte[] payload) {
        int size = 8 + payload.length;
        byte[] box = new byte[size];
        writeUint32BE(box, 0, size);
        byte[] t = type.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(t, 0, box, 4, Math.min(4, t.length));
        System.arraycopy(payload, 0, box, 8, payload.length);
        return box;
    }

    private static byte[] makeMp4HdlrBox() {
        byte[] b = new byte[33];
        writeUint32BE(b, 0, 33);
        b[4] = 'h'; b[5] = 'd'; b[6] = 'l'; b[7] = 'r';
        b[16] = 'm'; b[17] = 'd'; b[18] = 'i'; b[19] = 'r';
        b[20] = 'a'; b[21] = 'p'; b[22] = 'p'; b[23] = 'l';
        return b;
    }

    private static void shiftMoovChunkOffsets(byte[] buf, int start, int end, int oldMoovEnd, int delta) {
        int pos = start;
        while (pos + 8 <= end) {
            long size = readUint32BE(buf, pos);
            String type = new String(buf, pos + 4, 4, StandardCharsets.ISO_8859_1);
            if (size < 8 || pos + size > end) break;
            int childEnd = (int) (pos + size);
            if ("trak".equals(type) || "mdia".equals(type) || "minf".equals(type) || "stbl".equals(type)) {
                shiftMoovChunkOffsets(buf, pos + 8, childEnd, oldMoovEnd, delta);
            } else if ("stco".equals(type) && pos + 16 <= childEnd) {
                int count = (int) readUint32BE(buf, pos + 12);
                for (int i = 0; i < count; i++) {
                    int off = pos + 16 + i * 4;
                    if (off + 4 > childEnd) break;
                    long v = readUint32BE(buf, off);
                    if (v >= oldMoovEnd) writeUint32BE(buf, off, v + delta);
                }
            } else if ("co64".equals(type) && pos + 16 <= childEnd) {
                int count = (int) readUint32BE(buf, pos + 12);
                for (int i = 0; i < count; i++) {
                    int off = pos + 16 + i * 8;
                    if (off + 8 > childEnd) break;
                    long v = readUint64BE(buf, off);
                    if (v >= oldMoovEnd) writeUint64BE(buf, off, v + delta);
                }
            }
            pos = childEnd;
        }
    }

    private static void shiftMoofBaseOffsets(byte[] buf, int start, int end, int oldMoovEnd, int delta) {
        int pos = start;
        while (pos + 8 <= end) {
            long size = readUint32BE(buf, pos);
            String type = new String(buf, pos + 4, 4, StandardCharsets.ISO_8859_1);
            if (size < 8 || pos + size > end) break;
            int childEnd = (int) (pos + size);
            if ("moof".equals(type) || "traf".equals(type)) {
                shiftMoofBaseOffsets(buf, pos + 8, childEnd, oldMoovEnd, delta);
            } else if ("tfhd".equals(type) && pos + 16 <= childEnd) {
                int tfFlags = ((buf[pos + 9] & 0xFF) << 16) | ((buf[pos + 10] & 0xFF) << 8) | (buf[pos + 11] & 0xFF);
                if ((tfFlags & 0x01) != 0 && pos + 24 <= childEnd) {
                    long baseOff = readUint64BE(buf, pos + 16);
                    if (baseOff >= oldMoovEnd) writeUint64BE(buf, pos + 16, baseOff + delta);
                }
            }
            pos = childEnd;
        }
    }

    private static long readUint32BE(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }

    private static void writeUint32BE(byte[] b, int off, long val) {
        b[off] = (byte) ((val >>> 24) & 0xFF);
        b[off + 1] = (byte) ((val >>> 16) & 0xFF);
        b[off + 2] = (byte) ((val >>> 8) & 0xFF);
        b[off + 3] = (byte) (val & 0xFF);
    }

    private static long readUint64BE(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 56)
                | ((b[off + 1] & 0xFFL) << 48)
                | ((b[off + 2] & 0xFFL) << 40)
                | ((b[off + 3] & 0xFFL) << 32)
                | ((b[off + 4] & 0xFFL) << 24)
                | ((b[off + 5] & 0xFFL) << 16)
                | ((b[off + 6] & 0xFFL) << 8)
                | (b[off + 7] & 0xFFL);
    }

    private static void writeUint64BE(byte[] b, int off, long val) {
        b[off] = (byte) ((val >>> 56) & 0xFF);
        b[off + 1] = (byte) ((val >>> 48) & 0xFF);
        b[off + 2] = (byte) ((val >>> 40) & 0xFF);
        b[off + 3] = (byte) ((val >>> 32) & 0xFF);
        b[off + 4] = (byte) ((val >>> 24) & 0xFF);
        b[off + 5] = (byte) ((val >>> 16) & 0xFF);
        b[off + 6] = (byte) ((val >>> 8) & 0xFF);
        b[off + 7] = (byte) (val & 0xFF);
    }

    // ==================== YOUTUBE MUSIC ====================

    private static String readYtRuns(JSONObject textObj) {
        if (textObj == null) return "";
        JSONArray runs = textObj.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text", ""));
        }
        return sb.toString().trim();
    }

    private static String readYtThumbs(JSONObject tr) {
        if (tr == null) return "";
        JSONObject mtr = tr.optJSONObject("musicThumbnailRenderer");
        JSONObject tObj = mtr != null ? mtr.optJSONObject("thumbnail") : tr;
        JSONArray thumbs = tObj != null ? tObj.optJSONArray("thumbnails") : null;
        if (thumbs == null || thumbs.length() == 0) return "";
        JSONObject last = thumbs.optJSONObject(thumbs.length() - 1);
        if (last == null) return "";
        String url = last.optString("url", "");
        if (url.contains("=w120-h120")) url = url.replace("=w120-h120", "=w544-h544");
        if (url.contains("=w60-h60")) url = url.replace("=w60-h60", "=w544-h544");
        return url;
    }

    private static JSObject parseYtTrackRenderer(JSONObject renderer) {
        if (renderer == null) return null;
        JSONObject pid = renderer.optJSONObject("playlistItemData");
        String videoId = pid != null ? pid.optString("videoId", "") : "";
        if (videoId.isEmpty()) return null;

        JSONArray flex = renderer.optJSONArray("flexColumns");
        String title = flex != null && flex.length() > 0 ? readRunsText(flex.optJSONObject(0)) : "";
        if (title.isEmpty()) return null;
        String sub = flex != null && flex.length() > 1 ? readRunsText(flex.optJSONObject(1)) : "";
        String[] parts = sub.split("•");
        String firstPart = parts.length > 0 ? parts[0].trim() : "";
        String artist = firstPart.contains("lượt xem") ? "" : firstPart;
        String secondPart = parts.length > 2 ? parts[1].trim() : "";
        String album = secondPart.contains(":") ? "" : secondPart;
        String lastPart = parts.length > 0 ? parts[parts.length - 1].trim() : "";
        long durationMs = lastPart.contains(":") ? parseDurationMs(lastPart) : 0L;
        if (durationMs == 0L) {
            JSONArray fixed = renderer.optJSONArray("fixedColumns");
            if (fixed != null && fixed.length() > 0) {
                JSONObject f0 = fixed.optJSONObject(0);
                JSONObject fc = f0 != null ? f0.optJSONObject("musicResponsiveListItemFixedColumnRenderer") : null;
                durationMs = parseDurationMs(readYtRuns(fc != null ? fc.optJSONObject("text") : null));
            }
        }
        String thumb = readYtThumbs(renderer.optJSONObject("thumbnail"));

        JSObject item = new JSObject();
        item.put("id", "ytmusic:" + videoId);
        item.put("source", "ytmusic");
        item.put("externalId", videoId);
        item.put("title", title);
        item.put("artist", artist);
        item.put("album", album);
        item.put("durationMs", durationMs);
        item.put("artworkUrl", thumb);
        item.put("streamUrl", "");
        return item;
    }

    private JSONObject postYtMusic(String endpoint, JSONObject extraBody) {
        try {
            JSONObject body = extraBody != null ? extraBody : new JSONObject();
            JSONObject ctx = new JSONObject();
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB_REMIX");
            client.put("clientVersion", "1.20241127.01.00");
            client.put("hl", "vi");
            client.put("gl", "VN");
            ctx.put("client", client);
            body.put("context", ctx);

            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/json");
            headers.put("Origin", "https://music.youtube.com");
            headers.put("Referer", "https://music.youtube.com/");
            String raw = httpPostJson("https://music.youtube.com/youtubei/v1/" + endpoint + "?prettyPrint=false", body.toString(), UA_DESKTOP, headers);
            return raw != null ? new JSONObject(raw) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private List<JSObject> searchYouTubeMusic(String query) {
        List<JSObject> out = new ArrayList<>();
        try {
            JSONObject body = new JSONObject();
            body.put("query", query);
            body.put("params", "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D");
            JSONObject root = postYtMusic("search", body);
            if (root == null) return out;

            JSONObject contents = root.optJSONObject("contents");
            JSONObject tabbed = contents != null ? contents.optJSONObject("tabbedSearchResultsRenderer") : null;
            JSONArray tabs = tabbed != null ? tabbed.optJSONArray("tabs") : null;
            if (tabs == null || tabs.length() == 0) return out;
            JSONObject firstTab = tabs.optJSONObject(0);
            JSONObject tabRenderer = firstTab != null ? firstTab.optJSONObject("tabRenderer") : null;
            JSONObject tabContent = tabRenderer != null ? tabRenderer.optJSONObject("content") : null;
            JSONObject sectionList = tabContent != null ? tabContent.optJSONObject("sectionListRenderer") : null;
            JSONArray sections = sectionList != null ? sectionList.optJSONArray("contents") : null;
            if (sections == null) return out;

            for (int s = 0; s < sections.length(); s++) {
                JSONObject secObj = sections.optJSONObject(s);
                JSONObject shelf = secObj != null ? secObj.optJSONObject("musicShelfRenderer") : null;
                if (shelf == null) continue;
                JSONArray items = shelf.optJSONArray("contents");
                if (items == null) continue;
                for (int i = 0; i < items.length() && out.size() < 15; i++) {
                    JSONObject itemWrap = items.optJSONObject(i);
                    JSObject parsed = parseYtTrackRenderer(itemWrap != null ? itemWrap.optJSONObject("musicResponsiveListItemRenderer") : null);
                    if (parsed != null) out.add(parsed);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private List<JSObject> fetchYouTubeMusicPlaylistTracks(String browseId) {
        List<JSObject> out = new ArrayList<>();
        try {
            String targetId = browseId == null ? "" : browseId.trim();
            if (targetId.isEmpty()) return out;
            if (targetId.startsWith("PL") || targetId.startsWith("OLAK")) {
                targetId = "VL" + targetId;
            }
            JSONObject body = new JSONObject();
            body.put("browseId", targetId);
            JSONObject root = postYtMusic("browse", body);
            if (root == null) return out;

            JSONObject contents = root.optJSONObject("contents");
            JSONArray sections = null;
            JSONObject twoCol = contents != null ? contents.optJSONObject("twoColumnBrowseResultsRenderer") : null;
            if (twoCol != null) {
                JSONObject secCont = twoCol.optJSONObject("secondaryContents");
                JSONObject slr = secCont != null ? secCont.optJSONObject("sectionListRenderer") : null;
                if (slr != null) sections = slr.optJSONArray("contents");
            }
            if (sections == null && contents != null) {
                JSONObject singleCol = contents.optJSONObject("singleColumnBrowseResultsRenderer");
                JSONArray tabs = singleCol != null ? singleCol.optJSONArray("tabs") : null;
                JSONObject t0 = tabs != null && tabs.length() > 0 ? tabs.optJSONObject(0) : null;
                JSONObject tr = t0 != null ? t0.optJSONObject("tabRenderer") : null;
                JSONObject tc = tr != null ? tr.optJSONObject("content") : null;
                JSONObject slr = tc != null ? tc.optJSONObject("sectionListRenderer") : null;
                if (slr != null) sections = slr.optJSONArray("contents");
            }
            if (sections == null) return out;

            Set<String> seen = new HashSet<>();
            for (int s = 0; s < sections.length(); s++) {
                JSONObject sec = sections.optJSONObject(s);
                if (sec == null) continue;
                JSONObject shelf = sec.optJSONObject("musicPlaylistShelfRenderer");
                if (shelf == null) shelf = sec.optJSONObject("musicShelfRenderer");
                if (shelf == null) continue;
                JSONArray items = shelf.optJSONArray("contents");
                if (items == null) continue;
                for (int i = 0; i < items.length() && out.size() < 60; i++) {
                    JSONObject wrap = items.optJSONObject(i);
                    JSObject tr = parseYtTrackRenderer(wrap != null ? wrap.optJSONObject("musicResponsiveListItemRenderer") : null);
                    if (tr != null) {
                        String vid = tr.getString("externalId", "");
                        if (!vid.isEmpty() && !seen.contains(vid)) {
                            seen.add(vid);
                            out.add(tr);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private ExploreData exploreYouTubeMusic() {
        ExploreData ed = new ExploreData();
        try {
            JSONObject cBody = new JSONObject();
            cBody.put("browseId", "FEmusic_charts");
            JSONObject eBody = new JSONObject();
            eBody.put("browseId", "FEmusic_explore");
            JSONObject sBody = new JSONObject();
            sBody.put("query", "Top Hits Nhạc Việt");
            sBody.put("params", "EgeKAQQoAEABagwQDhAKEAMQBRAJEAQ%3D");

            Future<JSONObject> fCharts = pool.submit(() -> postYtMusic("browse", cBody));
            Future<JSONObject> fExplore = pool.submit(() -> postYtMusic("browse", eBody));
            Future<JSONObject> fVn = pool.submit(() -> postYtMusic("search", sBody));

            JSONObject chartsData = fCharts.get();
            JSONObject exploreData = fExplore.get();
            JSONObject vnData = fVn.get();

            Set<String> seenPl = new HashSet<>();
            Set<String> seenTracks = new HashSet<>();

            if (vnData != null) {
                JSONObject contents = vnData.optJSONObject("contents");
                JSONObject tabbed = contents != null ? contents.optJSONObject("tabbedSearchResultsRenderer") : null;
                JSONArray tabs = tabbed != null ? tabbed.optJSONArray("tabs") : null;
                JSONObject tr0 = tabs != null && tabs.length() > 0 ? tabs.optJSONObject(0).optJSONObject("tabRenderer") : null;
                JSONObject tc = tr0 != null ? tr0.optJSONObject("content") : null;
                JSONObject slr = tc != null ? tc.optJSONObject("sectionListRenderer") : null;
                JSONArray secs = slr != null ? slr.optJSONArray("contents") : null;
                if (secs != null) {
                    for (int s = 0; s < secs.length(); s++) {
                        JSONObject shelf = secs.optJSONObject(s).optJSONObject("musicShelfRenderer");
                        JSONArray items = shelf != null ? shelf.optJSONArray("contents") : null;
                        if (items == null) continue;
                        for (int i = 0; i < Math.min(8, items.length()); i++) {
                            JSONObject ren = items.optJSONObject(i).optJSONObject("musicResponsiveListItemRenderer");
                            if (ren == null) continue;
                            JSONObject nav = ren.optJSONObject("navigationEndpoint");
                            JSONObject be = nav != null ? nav.optJSONObject("browseEndpoint") : null;
                            String bid = be != null ? be.optString("browseId", "") : "";
                            if (bid.isEmpty() || seenPl.contains(bid)) continue;
                            JSONArray flex = ren.optJSONArray("flexColumns");
                            String title = flex != null && flex.length() > 0 ? readRunsText(flex.optJSONObject(0)) : "";
                            if (title.isEmpty()) continue;
                            String sub = flex != null && flex.length() > 1 ? readRunsText(flex.optJSONObject(1)) : "YouTube Music";
                            seenPl.add(bid);
                            JSObject pl = new JSObject();
                            pl.put("id", "ytmusic:" + bid);
                            pl.put("source", "ytmusic");
                            pl.put("externalId", bid);
                            pl.put("title", title);
                            pl.put("subtitle", sub);
                            pl.put("artworkUrl", readYtThumbs(ren.optJSONObject("thumbnail")));
                            ed.playlists.add(pl);
                        }
                    }
                }
            }

            String firstChartBid = "";
            if (chartsData != null) {
                JSONObject single = chartsData.optJSONObject("contents") != null ? chartsData.optJSONObject("contents").optJSONObject("singleColumnBrowseResultsRenderer") : null;
                JSONArray tabs = single != null ? single.optJSONArray("tabs") : null;
                JSONObject tr0 = tabs != null && tabs.length() > 0 ? tabs.optJSONObject(0).optJSONObject("tabRenderer") : null;
                JSONObject tc = tr0 != null ? tr0.optJSONObject("content") : null;
                JSONObject slr = tc != null ? tc.optJSONObject("sectionListRenderer") : null;
                JSONArray secs = slr != null ? slr.optJSONArray("contents") : null;
                if (secs != null) {
                    for (int s = 0; s < secs.length(); s++) {
                        JSONObject car = secs.optJSONObject(s).optJSONObject("musicCarouselShelfRenderer");
                        JSONArray items = car != null ? car.optJSONArray("contents") : null;
                        if (items == null) continue;
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject item = items.optJSONObject(i);
                            if (item == null) continue;
                            JSONObject two = item.optJSONObject("musicTwoRowItemRenderer");
                            if (two != null) {
                                JSONObject nav = two.optJSONObject("navigationEndpoint");
                                JSONObject be = nav != null ? nav.optJSONObject("browseEndpoint") : null;
                                String bid = be != null ? be.optString("browseId", "") : "";
                                if (bid.isEmpty()) continue;
                                if (firstChartBid.isEmpty()) firstChartBid = bid;
                                String title = readYtRuns(two.optJSONObject("title"));
                                if (title.isEmpty() || seenPl.contains(bid)) continue;
                                seenPl.add(bid);
                                JSObject pl = new JSObject();
                                pl.put("id", "ytmusic:" + bid);
                                pl.put("source", "ytmusic");
                                pl.put("externalId", bid);
                                pl.put("title", title);
                                String sub = readYtRuns(two.optJSONObject("subtitle"));
                                pl.put("subtitle", sub.isEmpty() ? "Bảng xếp hạng YT Music" : sub);
                                pl.put("artworkUrl", readYtThumbs(two.optJSONObject("thumbnailRenderer")));
                                ed.playlists.add(pl);
                            } else {
                                JSObject tr = parseYtTrackRenderer(item.optJSONObject("musicResponsiveListItemRenderer"));
                                if (tr != null && seenTracks.add(tr.getString("externalId", ""))) {
                                    ed.charts.add(tr);
                                }
                            }
                        }
                    }
                }
            }

            if (exploreData != null) {
                JSONObject single = exploreData.optJSONObject("contents") != null ? exploreData.optJSONObject("contents").optJSONObject("singleColumnBrowseResultsRenderer") : null;
                JSONArray tabs = single != null ? single.optJSONArray("tabs") : null;
                JSONObject tr0 = tabs != null && tabs.length() > 0 ? tabs.optJSONObject(0).optJSONObject("tabRenderer") : null;
                JSONObject tc = tr0 != null ? tr0.optJSONObject("content") : null;
                JSONObject slr = tc != null ? tc.optJSONObject("sectionListRenderer") : null;
                JSONArray secs = slr != null ? slr.optJSONArray("contents") : null;
                if (secs != null) {
                    for (int s = 0; s < secs.length(); s++) {
                        JSONObject car = secs.optJSONObject(s).optJSONObject("musicCarouselShelfRenderer");
                        JSONArray items = car != null ? car.optJSONArray("contents") : null;
                        if (items == null) continue;
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject item = items.optJSONObject(i);
                            if (item == null) continue;
                            JSONObject resp = item.optJSONObject("musicResponsiveListItemRenderer");
                            if (resp != null) {
                                JSObject tr = parseYtTrackRenderer(resp);
                                if (tr != null && seenTracks.add(tr.getString("externalId", "")) && ed.charts.size() < 30) {
                                    ed.charts.add(tr);
                                }
                            } else {
                                JSONObject two = item.optJSONObject("musicTwoRowItemRenderer");
                                if (two != null && ed.playlists.size() < 18) {
                                    JSONObject nav = two.optJSONObject("navigationEndpoint");
                                    JSONObject be = nav != null ? nav.optJSONObject("browseEndpoint") : null;
                                    String bid = be != null ? be.optString("browseId", "") : "";
                                    String title = readYtRuns(two.optJSONObject("title"));
                                    if (!bid.isEmpty() && !title.isEmpty() && seenPl.add(bid)) {
                                        JSObject pl = new JSObject();
                                        pl.put("id", "ytmusic:" + bid);
                                        pl.put("source", "ytmusic");
                                        pl.put("externalId", bid);
                                        pl.put("title", title);
                                        String sub = readYtRuns(two.optJSONObject("subtitle"));
                                        pl.put("subtitle", sub.isEmpty() ? "Đề xuất YT Music" : sub);
                                        pl.put("artworkUrl", readYtThumbs(two.optJSONObject("thumbnailRenderer")));
                                        ed.playlists.add(pl);
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (ed.charts.size() < 15 && !firstChartBid.isEmpty()) {
                List<JSObject> extra = fetchYouTubeMusicPlaylistTracks(firstChartBid);
                for (JSObject tr : extra) {
                    if (ed.charts.size() >= 30) break;
                    if (seenTracks.add(tr.getString("externalId", ""))) {
                        ed.charts.add(tr);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ed;
    }

    private static final String UA_IOS = "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X)";
    private static final String UA_ANDROID_MUSIC = "com.google.android.apps.youtube.music/7.16.53 (Linux; U; Android 13; en_US) gzip";

    private static class AudioCand {
        final String url;
        final String mime;
        final int bitrate;
        final boolean isMp4;

        AudioCand(String url, String mime, int bitrate, boolean isMp4) {
            this.url = url;
            this.mime = mime;
            this.bitrate = bitrate;
            this.isMp4 = isMp4;
        }
    }

    private static List<AudioCand> sortAudioCandidates(List<AudioCand> list, String quality) {
        final String q = quality == null ? "320" : quality;
        Collections.sort(list, (a, b) -> {
            if (a.isMp4 != b.isMp4) return a.isMp4 ? -1 : 1;
            if ("128".equals(q)) {
                int da = Math.abs(a.bitrate - 128000);
                int db = Math.abs(b.bitrate - 128000);
                return Integer.compare(da, db);
            }
            return Integer.compare(b.bitrate, a.bitrate);
        });
        return list;
    }

    private static boolean probeStreamUrl(String urlStr, String ua, String source) {
        if (urlStr == null || !urlStr.startsWith("http")) return false;
        HttpURLConnection conn = null;
        try {
            String curUrl = urlStr;
            for (int hop = 0; hop < 5; hop++) {
                URL parsed = new URL(curUrl);
                conn = (HttpURLConnection) parsed.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", ua != null && !ua.isEmpty() ? ua : UA_DESKTOP);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("Range", "bytes=0-1023");
                if ("nhaccuatui".equals(source)) conn.setRequestProperty("Referer", "https://www.nhaccuatui.com/");
                else if ("zingmp3".equals(source)) conn.setRequestProperty("Referer", "https://zingmp3.vn/");
                else if (parsed.getHost() != null && (parsed.getHost().contains("googlevideo") || parsed.getHost().contains("youtube"))) {
                    conn.setRequestProperty("Referer", "https://www.youtube.com/");
                    conn.setRequestProperty("Origin", "https://www.youtube.com");
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || loc.isEmpty()) return false;
                    curUrl = new URL(parsed, loc).toString();
                    continue;
                }
                if (code != 200 && code != 206) return false;
                String ct = conn.getContentType();
                String lowerCt = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
                if (lowerCt.contains("text/html") || lowerCt.contains("mpegurl")) return false;
                try (InputStream is = conn.getInputStream()) {
                    byte[] sample = new byte[64];
                    int r = is.read(sample);
                    if (r <= 0) return false;
                    String head = new String(sample, 0, Math.min(r, 16), StandardCharsets.US_ASCII).trim();
                    if (head.startsWith("<") || head.startsWith("#EXTM3U")) return false;
                }
                return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private JSObject resolveYouTubeMusic(String videoId, String title, String artist, String quality) {
        JSObject out = new JSObject();
        try {
            JSONObject iosClient = new JSONObject();
            iosClient.put("clientName", "IOS");
            iosClient.put("clientVersion", "19.29.1");
            iosClient.put("deviceMake", "Apple");
            iosClient.put("deviceModel", "iPhone16,2");
            iosClient.put("osName", "iOS");
            iosClient.put("osVersion", "17.5.1.21F90");
            iosClient.put("hl", "vi");
            iosClient.put("gl", "VN");

            JSONObject vrClient = new JSONObject();
            vrClient.put("clientName", "ANDROID_VR");
            vrClient.put("clientVersion", "1.60.19");
            vrClient.put("deviceMake", "Oculus");
            vrClient.put("deviceModel", "Quest 3");
            vrClient.put("osName", "Android");
            vrClient.put("osVersion", "12L");
            vrClient.put("androidSdkVersion", 32);
            vrClient.put("hl", "vi");
            vrClient.put("gl", "VN");

            JSONObject musicClient = new JSONObject();
            musicClient.put("clientName", "ANDROID_MUSIC");
            musicClient.put("clientVersion", "7.16.53");
            musicClient.put("osName", "Android");
            musicClient.put("osVersion", "13");
            musicClient.put("androidSdkVersion", 33);
            musicClient.put("hl", "vi");
            musicClient.put("gl", "VN");

            JSONObject[] clients = new JSONObject[]{vrClient, musicClient, iosClient};
            String[] uas = new String[]{UA_ANDROID_VR, UA_ANDROID_MUSIC, UA_IOS};
            String[] endpoints = new String[]{
                    "https://music.youtube.com/youtubei/v1/player?prettyPrint=false",
                    "https://music.youtube.com/youtubei/v1/player?prettyPrint=false",
                    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
            };

            for (int cIdx = 0; cIdx < clients.length && out.getString("streamUrl", "").isEmpty(); cIdx++) {
                try {
                    JSONObject body = new JSONObject();
                    JSONObject ctx = new JSONObject();
                    ctx.put("client", clients[cIdx]);
                    body.put("context", ctx);
                    body.put("videoId", videoId);
                    body.put("racyCheckOk", true);
                    body.put("contentCheckOk", true);

                    Map<String, String> hdrs = new HashMap<>();
                    hdrs.put("Content-Type", "application/json");
                    String raw = httpPostJson(endpoints[cIdx], body.toString(), uas[cIdx], hdrs);
                    if (raw == null) continue;
                    JSONObject j = new JSONObject(raw);
                    JSONObject sd = j.optJSONObject("streamingData");
                    if (sd == null) continue;
                    JSONArray adaptive = sd.optJSONArray("adaptiveFormats");
                    if (adaptive == null) continue;

                    List<AudioCand> cands = new ArrayList<>();
                    for (int i = 0; i < adaptive.length(); i++) {
                        JSONObject f = adaptive.optJSONObject(i);
                        if (f == null) continue;
                        String mt = f.optString("mimeType", "");
                        String url = f.optString("url", "");
                        if (!mt.startsWith("audio/") || url.isEmpty()) continue;
                        cands.add(new AudioCand(url, mt.split(";")[0].trim(), f.optInt("bitrate", 0), mt.contains("audio/mp4") || mt.contains("audio/mpeg")));
                    }
                    sortAudioCandidates(cands, quality);
                    for (int i = 0; i < Math.min(4, cands.size()); i++) {
                        AudioCand cand = cands.get(i);
                        if (probeStreamUrl(cand.url, uas[cIdx], "ytmusic")) {
                            out.put("streamUrl", cand.url);
                            out.put("mimeType", cand.mime);
                            out.put("userAgent", uas[cIdx]);
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }

        // Multi-Piped mirror fallback
        if (out.getString("streamUrl", "").isEmpty()) {
            String[] mirrors = new String[]{
                    "https://api.piped.private.coffee",
                    "https://pipedapi.kavin.rocks",
                    "https://pipedapi.adminforge.de",
                    "https://pipedapi.leptons.xyz"
            };
            for (String host : mirrors) {
                if (!out.getString("streamUrl", "").isEmpty()) break;
                try {
                    String pRaw = httpGetText(host + "/streams/" + URLEncoder.encode(videoId, "UTF-8"), UA_DESKTOP, null);
                    if (pRaw == null) continue;
                    JSONObject pj = new JSONObject(pRaw);
                    JSONArray streams = pj.optJSONArray("audioStreams");
                    if (streams == null) continue;
                    List<AudioCand> cands = new ArrayList<>();
                    for (int i = 0; i < streams.length(); i++) {
                        JSONObject st = streams.optJSONObject(i);
                        if (st == null) continue;
                        String url = st.optString("url", "");
                        String mt = st.optString("mimeType", "audio/mp4");
                        if (!url.isEmpty() && mt.startsWith("audio/")) {
                            cands.add(new AudioCand(url, mt.split(";")[0].trim(), st.optInt("bitrate", 0), mt.contains("mp4") || mt.contains("m4a")));
                        }
                    }
                    sortAudioCandidates(cands, quality);
                    for (int i = 0; i < Math.min(2, cands.size()); i++) {
                        AudioCand cand = cands.get(i);
                        if (probeStreamUrl(cand.url, UA_DESKTOP, "ytmusic")) {
                            out.put("streamUrl", cand.url);
                            out.put("mimeType", cand.mime);
                            out.put("userAgent", UA_DESKTOP);
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // Cross-source audio fallback if YouTube Music returns LOGIN_REQUIRED / 403
        if (out.getString("streamUrl", "").isEmpty() && !title.isEmpty()) {
            String cleaned = title.replaceAll("(?i)\\s*[\\[(][^)\\]]*(official|mv|video|lyric|audio|live|hd|4k)[^)\\]]*[\\])]", "").trim();
            String qStr = ((cleaned.isEmpty() ? title : cleaned) + " " + artist).trim();
            List<JSObject> nct = searchNhacCuaTui(qStr);
            for (JSObject item : nct) {
                String nKey = item.getString("externalId", "");
                if (!nKey.isEmpty()) {
                    JSObject nRes = resolveNhacCuaTui(nKey, title, artist, quality);
                    String st = nRes.getString("streamUrl", "");
                    if (!st.isEmpty() && probeStreamUrl(st, UA_DESKTOP, "nhaccuatui")) {
                        out.put("streamUrl", st);
                        out.put("mimeType", "audio/mpeg");
                        out.put("userAgent", UA_DESKTOP);
                        if (!nRes.getString("lyricsText", "").isEmpty()) {
                            out.put("lyricsText", nRes.getString("lyricsText", ""));
                        }
                        break;
                    }
                }
            }
            if (out.getString("streamUrl", "").isEmpty()) {
                List<JSObject> zHits = searchZingMp3(qStr);
                for (int zi = 0; zi < Math.min(3, zHits.size()) && out.getString("streamUrl", "").isEmpty(); zi++) {
                    String zId = zHits.get(zi).getString("externalId", "");
                    if (!zId.isEmpty()) {
                        JSObject zRes = resolveZingMp3(zId, "", "", quality);
                        String chosen = zRes.getString("streamUrl", "");
                        if (!chosen.isEmpty() && probeStreamUrl(chosen, UA_DESKTOP, "zingmp3")) {
                            out.put("streamUrl", chosen);
                            out.put("mimeType", "audio/mpeg");
                            out.put("userAgent", UA_DESKTOP);
                            if (!zRes.getString("lyricsText", "").isEmpty()) {
                                out.put("lyricsText", zRes.getString("lyricsText", ""));
                            }
                        }
                    }
                }
            }
        }

        // Try LRCLIB synced lyrics
        if (out.getString("lyricsText", "").isEmpty() && !title.isEmpty()) {
            String lrc = fetchLrcLib(title, artist);
            if (!lrc.isEmpty()) {
                out.put("lyricsText", lrc);
            }
        }
        return out;
    }

    // ==================== ZING MP3 ====================

    private void ensureZingCookies() {
        long now = System.currentTimeMillis();
        if (!cachedZingCookies.isEmpty() && now - cachedZingCookiesAt < 10 * 60 * 1000L) return;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://zingmp3.vn/").openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", UA_DESKTOP);
            conn.getResponseCode();
            List<String> setCookies = conn.getHeaderFields().get("Set-Cookie");
            if (setCookies != null && !setCookies.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (String sc : setCookies) {
                    String pair = sc.split(";")[0];
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(pair);
                }
                cachedZingCookies = sb.toString();
                cachedZingCookiesAt = now;
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private JSONObject callZingApi(String path, Map<String, String> extra) {
        try {
            ensureZingCookies();
            String ctime = String.valueOf(System.currentTimeMillis() / 1000L);
            Map<String, String> signMap = new HashMap<>();
            signMap.put("ctime", ctime);
            signMap.put("version", ZING_VERSION);
            if (extra != null) {
                for (Map.Entry<String, String> e : extra.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty()) {
                        signMap.put(e.getKey(), e.getValue());
                    }
                }
            }
            String[] allowed = new String[]{"count", "ctime", "id", "page", "type", "version"};
            StringBuilder paramStr = new StringBuilder();
            for (String k : allowed) {
                String v = signMap.get(k);
                if (v != null && !v.isEmpty()) {
                    paramStr.append(k).append('=').append(v);
                }
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] sha = md.digest(paramStr.toString().getBytes(StandardCharsets.UTF_8));
            String shaHex = toHex(sha);

            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(ZING_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            byte[] h = mac.doFinal((path + shaHex).getBytes(StandardCharsets.UTF_8));
            String sig = toHex(h);

            StringBuilder urlSb = new StringBuilder("https://zingmp3.vn").append(path).append("?");
            for (Map.Entry<String, String> e : signMap.entrySet()) {
                urlSb.append(URLEncoder.encode(e.getKey(), "UTF-8"))
                        .append('=')
                        .append(URLEncoder.encode(e.getValue(), "UTF-8"))
                        .append('&');
            }
            urlSb.append("sig=").append(sig).append("&apiKey=").append(ZING_API_KEY);

            Map<String, String> hdrs = new HashMap<>();
            hdrs.put("Referer", "https://zingmp3.vn/");
            if (!cachedZingCookies.isEmpty()) hdrs.put("Cookie", cachedZingCookies);
            String txt = httpGetText(urlSb.toString(), UA_DESKTOP, hdrs);
            if (txt != null) return new JSONObject(txt);
        } catch (Exception ignored) {
        }
        return null;
    }

    private static JSObject mapZingSong(JSONObject it) {
        if (it == null) return null;
        String id = it.optString("encodeId", "");
        if (id.isEmpty()) return null;
        String thumb = it.optString("thumbnailM", it.optString("thumbnail", ""));
        String album = it.optJSONObject("album") != null ? it.optJSONObject("album").optString("title", "") : "";
        JSObject obj = new JSObject();
        obj.put("id", "zingmp3:" + id);
        obj.put("source", "zingmp3");
        obj.put("externalId", id);
        obj.put("title", it.optString("title", ""));
        obj.put("artist", it.optString("artistsNames", ""));
        obj.put("album", album);
        obj.put("durationMs", it.optLong("duration", 0L) * 1000L);
        obj.put("artworkUrl", thumb);
        obj.put("streamUrl", "");
        return obj;
    }

    private List<JSObject> searchZingMp3(String query) {
        List<JSObject> out = new ArrayList<>();
        try {
            Map<String, String> params = new HashMap<>();
            params.put("q", query);
            params.put("type", "song");
            params.put("page", "1");
            params.put("count", "15");
            JSONObject res = callZingApi("/api/v2/search", params);
            if (res == null || res.optInt("err", -1) != 0) return out;
            JSONObject dataObj = res.optJSONObject("data");
            JSONArray items = dataObj != null ? dataObj.optJSONArray("items") : null;
            if (items == null) return out;
            for (int i = 0; i < items.length(); i++) {
                JSObject obj = mapZingSong(items.optJSONObject(i));
                if (obj != null) out.add(obj);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private List<JSObject> fetchZingPlaylistTracks(String id) {
        List<JSObject> out = new ArrayList<>();
        try {
            Map<String, String> p = new HashMap<>();
            p.put("id", id);
            JSONObject res = callZingApi("/api/v2/page/get/playlist", p);
            if (res == null || res.optInt("err", -1) != 0) return out;
            JSONObject data = res.optJSONObject("data");
            JSONObject song = data != null ? data.optJSONObject("song") : null;
            JSONArray items = song != null ? song.optJSONArray("items") : null;
            if (items == null) return out;
            for (int i = 0; i < items.length() && out.size() < 60; i++) {
                JSObject obj = mapZingSong(items.optJSONObject(i));
                if (obj != null) out.add(obj);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private ExploreData exploreZingMp3() {
        ExploreData ed = new ExploreData();
        try {
            Map<String, String> homeParams = new HashMap<>();
            homeParams.put("page", "1");
            homeParams.put("count", "30");
            Future<JSONObject> fChart = pool.submit(() -> callZingApi("/api/v2/page/get/chart-home", null));
            Future<JSONObject> fHome = pool.submit(() -> callZingApi("/api/v2/page/get/home", homeParams));

            JSONObject chartRes = fChart.get();
            JSONObject homeRes = fHome.get();
            Set<String> seenPl = new HashSet<>();

            if (chartRes != null && chartRes.optInt("err", -1) == 0) {
                JSONObject data = chartRes.optJSONObject("data");
                if (data != null) {
                    JSONObject rt = data.optJSONObject("RTChart");
                    JSONArray rtItems = rt != null ? rt.optJSONArray("items") : null;
                    if (rtItems != null) {
                        for (int i = 0; i < rtItems.length() && ed.charts.size() < 30; i++) {
                            JSObject obj = mapZingSong(rtItems.optJSONObject(i));
                            if (obj != null) ed.charts.add(obj);
                        }
                    }
                    JSONObject wc = data.optJSONObject("weekChart");
                    if (wc != null) {
                        String[][] labels = new String[][]{
                                {"vn", "BXH Tuần Nhạc Việt"},
                                {"us", "BXH Tuần Âu Mỹ"},
                                {"korea", "BXH Tuần K-Pop"}
                        };
                        for (String[] pair : labels) {
                            JSONObject blk = wc.optJSONObject(pair[0]);
                            if (blk == null) continue;
                            String pid = blk.optString("playlistId", "");
                            if (pid.isEmpty() || !seenPl.add(pid)) continue;
                            JSONArray items = blk.optJSONArray("items");
                            JSONObject first = items != null && items.length() > 0 ? items.optJSONObject(0) : null;
                            String thumb = first != null ? first.optString("thumbnailM", first.optString("thumbnail", "")) : "";
                            JSObject pl = new JSObject();
                            pl.put("id", "zingmp3:" + pid);
                            pl.put("source", "zingmp3");
                            pl.put("externalId", pid);
                            pl.put("title", pair[1]);
                            pl.put("subtitle", "Bảng xếp hạng Zing MP3");
                            pl.put("artworkUrl", thumb);
                            ed.playlists.add(pl);
                        }
                    }
                }
            }

            if (homeRes != null && homeRes.optInt("err", -1) == 0) {
                JSONObject data = homeRes.optJSONObject("data");
                JSONArray secs = data != null ? data.optJSONArray("items") : null;
                if (secs != null) {
                    for (int s = 0; s < secs.length() && ed.playlists.size() < 18; s++) {
                        JSONObject sec = secs.optJSONObject(s);
                        if (sec == null || !"playlist".equals(sec.optString("sectionType", ""))) continue;
                        String secTitle = sec.optString("title", "Gợi ý Zing MP3");
                        JSONArray items = sec.optJSONArray("items");
                        if (items == null) continue;
                        for (int i = 0; i < items.length() && ed.playlists.size() < 18; i++) {
                            JSONObject it = items.optJSONObject(i);
                            if (it == null) continue;
                            String pid = it.optString("encodeId", "");
                            String title = it.optString("title", "");
                            if (pid.isEmpty() || title.isEmpty() || !seenPl.add(pid)) continue;
                            JSObject pl = new JSObject();
                            pl.put("id", "zingmp3:" + pid);
                            pl.put("source", "zingmp3");
                            pl.put("externalId", pid);
                            pl.put("title", title);
                            String artists = it.optString("artistsNames", "");
                            pl.put("subtitle", artists.isEmpty() ? secTitle : artists);
                            pl.put("artworkUrl", it.optString("thumbnailM", it.optString("thumbnail", "")));
                            ed.playlists.add(pl);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ed;
    }

    private JSObject resolveZingMp3(String id, String title, String artist, String quality) {
        JSObject out = new JSObject();
        try {
            Map<String, String> p = new HashMap<>();
            p.put("id", id);
            JSONObject st = callZingApi("/api/v2/song/get/streaming", p);
            if (st != null && st.optInt("err", -1) == 0) {
                JSONObject data = st.optJSONObject("data");
                if (data != null) {
                    String s320 = data.optString("320", "");
                    String s128 = data.optString("128", "");
                    boolean ok320 = !s320.isEmpty() && !"VIP".equalsIgnoreCase(s320) && s320.startsWith("http");
                    boolean ok128 = !s128.isEmpty() && !"VIP".equalsIgnoreCase(s128) && s128.startsWith("http");
                    String chosen = "128".equals(quality)
                            ? (ok128 ? s128 : (ok320 ? s320 : ""))
                            : (ok320 ? s320 : (ok128 ? s128 : ""));
                    if (chosen.startsWith("http") && probeStreamUrl(chosen, UA_DESKTOP, "zingmp3")) {
                        out.put("streamUrl", chosen);
                        out.put("mimeType", "audio/mpeg");
                        out.put("userAgent", UA_DESKTOP);
                    } else if (!chosen.equals(s128) && ok128 && probeStreamUrl(s128, UA_DESKTOP, "zingmp3")) {
                        out.put("streamUrl", s128);
                        out.put("mimeType", "audio/mpeg");
                        out.put("userAgent", UA_DESKTOP);
                    }
                }
            }

            JSONObject ly = callZingApi("/api/v2/lyric/get/lyric", p);
            if (ly != null && ly.optInt("err", -1) == 0) {
                JSONObject lData = ly.optJSONObject("data");
                if (lData != null) {
                    String lrcFile = lData.optString("file", "");
                    if (lrcFile.startsWith("http")) {
                        String lrcText = httpGetText(lrcFile, UA_DESKTOP, null);
                        if (lrcText != null && !lrcText.trim().isEmpty()) {
                            out.put("lyricsText", lrcText.trim());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Cross-source audio fallback if Zing geo-blocked / VIP-only
        if (out.getString("streamUrl", "").isEmpty() && !title.isEmpty()) {
            JSObject fb = fallbackAudioSearch(title, artist, quality);
            if (fb != null) {
                out.put("streamUrl", fb.getString("streamUrl", ""));
                out.put("mimeType", fb.getString("mimeType", "audio/mpeg"));
                out.put("userAgent", fb.getString("userAgent", UA_DESKTOP));
                if (out.getString("lyricsText", "").isEmpty()) {
                    out.put("lyricsText", fb.getString("lyricsText", ""));
                }
            }
        }
        return out;
    }

    // ==================== NHACCUATUI ====================

    private static final Pattern NUXT_DATA_RE = Pattern.compile("<script[^>]+id=\"__NUXT_DATA__\"[^>]*>([\\s\\S]*?)</script>");

    private Object nuxtDeref(JSONArray pool, Object v, int depth) {
        if (depth > 6 || v == null) return v;
        if (v instanceof Integer) {
            int idx = (Integer) v;
            if (idx >= 0 && idx < pool.length()) {
                return nuxtDeref(pool, pool.opt(idx), depth + 1);
            }
        }
        return v;
    }

    private List<JSObject> parseNctNuxtTracks(String html, int limit) {
        List<JSObject> out = new ArrayList<>();
        try {
            if (html == null) return out;
            Matcher m = NUXT_DATA_RE.matcher(html);
            if (!m.find()) return out;
            JSONArray pool = new JSONArray(m.group(1));

            Set<String> seenKeys = new HashSet<>();
            for (int i = 0; i < pool.length() && out.size() < limit; i++) {
                JSONObject raw = pool.optJSONObject(i);
                if (raw == null) continue;
                if (!raw.has("key") || !raw.has("name") || !raw.has("streamURL")) continue;
                String key = String.valueOf(nuxtDeref(pool, raw.opt("key"), 0));
                String name = String.valueOf(nuxtDeref(pool, raw.opt("name"), 0));
                if (key.isEmpty() || name.isEmpty() || seenKeys.contains(key)) continue;
                seenKeys.add(key);

                String artist = String.valueOf(nuxtDeref(pool, raw.opt("artistName"), 0));
                String image = String.valueOf(nuxtDeref(pool, raw.opt("image"), 0));
                Object durObj = nuxtDeref(pool, raw.opt("duration"), 0);
                long durMs = 0L;
                if (durObj instanceof Number) {
                    durMs = ((Number) durObj).longValue() * 1000L;
                } else if (durObj instanceof String) {
                    durMs = parseDurationMs((String) durObj);
                }

                String bestStream = extractBestNctStream(pool, raw.opt("streamURL"), "320");
                JSObject item = new JSObject();
                item.put("id", "nhaccuatui:" + key);
                item.put("source", "nhaccuatui");
                item.put("externalId", key);
                item.put("title", name);
                item.put("artist", "null".equals(artist) ? "" : artist);
                item.put("album", "NhacCuaTui");
                item.put("durationMs", durMs);
                item.put("artworkUrl", image.startsWith("http") ? image : "");
                item.put("streamUrl", bestStream);
                out.add(item);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private List<JSObject> searchNhacCuaTui(String query) {
        try {
            String url = "https://www.nhaccuatui.com/tim-kiem/bai-hat?q=" + URLEncoder.encode(query, "UTF-8");
            String html = httpGetText(url, UA_DESKTOP, null);
            return parseNctNuxtTracks(html, 15);
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
    }

    private List<JSObject> fetchNctPlaylistTracks(String id) {
        try {
            String cleanId = id == null ? "" : id.trim();
            if (cleanId.isEmpty()) return new ArrayList<>();
            String url = cleanId.startsWith("chart:")
                    ? ("https://www.nhaccuatui.com/bai-hat/" + cleanId.substring(6) + ".html")
                    : ("https://www.nhaccuatui.com/playlist/p." + URLEncoder.encode(cleanId, "UTF-8") + ".html");
            String html = httpGetText(url, UA_DESKTOP, null);
            return parseNctNuxtTracks(html, 60);
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
    }

    private ExploreData exploreNhacCuaTui() {
        ExploreData ed = new ExploreData();
        try {
            Future<String> fChart = pool.submit(() -> httpGetText("https://www.nhaccuatui.com/bai-hat/top-20.nhac-viet.html", UA_DESKTOP, null));
            Future<String> fHome = pool.submit(() -> httpGetText("https://www.nhaccuatui.com/", UA_DESKTOP, null));

            String chartHtml = fChart.get();
            String homeHtml = fHome.get();

            List<JSObject> charts = parseNctNuxtTracks(chartHtml, 30);
            ed.charts.addAll(charts);

            Set<String> seenPl = new HashSet<>();
            String thumb0 = !charts.isEmpty() ? charts.get(0).getString("artworkUrl", "") : "";
            String thumb1 = charts.size() > 1 ? charts.get(1).getString("artworkUrl", "") : thumb0;
            String thumb2 = charts.size() > 2 ? charts.get(2).getString("artworkUrl", "") : thumb0;
            String thumb3 = charts.size() > 3 ? charts.get(3).getString("artworkUrl", "") : thumb0;

            String[][] chartCards = new String[][]{
                    {"chart:top-20.nhac-viet", "BXH Nhạc Việt", "Top bài hát nổi bật NCT", thumb0},
                    {"chart:top-20.au-my", "BXH Âu Mỹ", "Top US-UK nổi bật NCT", thumb1},
                    {"chart:top-20.nhac-han", "BXH Nhạc Hàn", "Top K-Pop nổi bật NCT", thumb2},
                    {"chart:top-20.nhac-hoa", "BXH Nhạc Hoa", "Top C-Pop nổi bật NCT", thumb3}
            };
            for (String[] cc : chartCards) {
                if (seenPl.add(cc[0])) {
                    JSObject pl = new JSObject();
                    pl.put("id", "nhaccuatui:" + cc[0]);
                    pl.put("source", "nhaccuatui");
                    pl.put("externalId", cc[0]);
                    pl.put("title", cc[1]);
                    pl.put("subtitle", cc[2]);
                    pl.put("artworkUrl", cc[3]);
                    ed.playlists.add(pl);
                }
            }

            if (homeHtml != null) {
                Matcher m = NUXT_DATA_RE.matcher(homeHtml);
                if (m.find()) {
                    JSONArray poolArr = new JSONArray(m.group(1));
                    for (int i = 0; i < poolArr.length() && ed.playlists.size() < 18; i++) {
                        JSONObject raw = poolArr.optJSONObject(i);
                        if (raw == null) continue;
                        String type = String.valueOf(nuxtDeref(poolArr, raw.opt("type"), 0));
                        if (!"playlist".equalsIgnoreCase(type)) continue;
                        String key = String.valueOf(nuxtDeref(poolArr, raw.opt("key"), 0));
                        String name = String.valueOf(nuxtDeref(poolArr, raw.opt("name"), 0));
                        String img = String.valueOf(nuxtDeref(poolArr, raw.opt("image"), 0));
                        if (key.isEmpty() || name.isEmpty() || !seenPl.add(key)) continue;
                        JSObject pl = new JSObject();
                        pl.put("id", "nhaccuatui:" + key);
                        pl.put("source", "nhaccuatui");
                        pl.put("externalId", key);
                        pl.put("title", name);
                        pl.put("subtitle", "Playlist NhacCuaTui");
                        pl.put("artworkUrl", img.startsWith("http") ? img : "");
                        ed.playlists.add(pl);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ed;
    }

    private String extractBestNctStream(JSONArray pool, Object streamRef, String quality) {
        Object resolved = nuxtDeref(pool, streamRef, 0);
        if (!(resolved instanceof JSONArray)) return "";
        JSONArray arr = (JSONArray) resolved;
        String fallback = "";
        boolean wantLow = "128".equals(quality);
        for (int i = 0; i < arr.length(); i++) {
            Object entryObj = nuxtDeref(pool, arr.opt(i), 0);
            if (!(entryObj instanceof JSONObject)) continue;
            JSONObject entry = (JSONObject) entryObj;
            String st = String.valueOf(nuxtDeref(pool, entry.opt("stream"), 0));
            String dl = String.valueOf(nuxtDeref(pool, entry.opt("download"), 0));
            String url = st.startsWith("http") ? st : (dl.startsWith("http") ? dl : "");
            if (url.isEmpty()) continue;
            if (wantLow && !url.contains("_hq.mp3")) return url;
            if (!wantLow && url.contains("_hq.mp3")) return url;
            if (fallback.isEmpty()) fallback = url;
        }
        return fallback;
    }

    private JSObject resolveNhacCuaTui(String key, String title, String artist, String quality) {
        JSObject out = new JSObject();
        try {
            String html = httpGetText("https://www.nhaccuatui.com/song/" + URLEncoder.encode(key, "UTF-8"), UA_DESKTOP, null);
            if (html != null) {
                Matcher m = NUXT_DATA_RE.matcher(html);
                if (m.find()) {
                    JSONArray pool = new JSONArray(m.group(1));
                    String stream = "";
                    String lrcUrl = "";
                    for (int i = 0; i < pool.length(); i++) {
                        Object val = pool.opt(i);
                        if (val instanceof String) {
                            String s = (String) val;
                            if (s.startsWith("https://") && s.contains(".lrc") && lrcUrl.isEmpty()) {
                                lrcUrl = s;
                            }
                        } else if (val instanceof JSONObject) {
                            JSONObject o = (JSONObject) val;
                            if (o.has("key") && o.has("streamURL")) {
                                String k = String.valueOf(nuxtDeref(pool, o.opt("key"), 0));
                                if (key.equals(k)) {
                                    stream = extractBestNctStream(pool, o.opt("streamURL"), quality);
                                }
                            }
                        }
                    }
                    if (!stream.isEmpty() && probeStreamUrl(stream, UA_DESKTOP, "nhaccuatui")) {
                        out.put("streamUrl", stream);
                        out.put("mimeType", "audio/mpeg");
                        out.put("userAgent", UA_DESKTOP);
                    }
                    if (!lrcUrl.isEmpty()) {
                        String lrcText = httpGetText(lrcUrl, UA_DESKTOP, null);
                        if (lrcText != null && !lrcText.trim().isEmpty()) {
                            out.put("lyricsText", lrcText.trim());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (out.getString("streamUrl", "").isEmpty() && !title.isEmpty()) {
            JSObject fb = fallbackAudioSearch(title, artist, quality);
            if (fb != null) {
                out.put("streamUrl", fb.getString("streamUrl", ""));
                out.put("mimeType", fb.getString("mimeType", "audio/mpeg"));
                out.put("userAgent", fb.getString("userAgent", UA_DESKTOP));
                if (out.getString("lyricsText", "").isEmpty()) {
                    out.put("lyricsText", fb.getString("lyricsText", ""));
                }
            }
        }
        if (out.getString("lyricsText", "").isEmpty() && !title.isEmpty()) {
            String lrc = fetchLrcLib(title, artist);
            if (!lrc.isEmpty()) out.put("lyricsText", lrc);
        }
        return out;
    }

    // ==================== SHARED HELPERS ====================

    private JSObject resolveTrackInternal(String source, String id, String title, String artist, String quality) {
        String q = (quality == null || quality.isEmpty()) ? "320" : quality;
        if ("ytmusic".equals(source)) return resolveYouTubeMusic(id, title, artist, q);
        if ("zingmp3".equals(source)) return resolveZingMp3(id, title, artist, q);
        if ("nhaccuatui".equals(source)) return resolveNhacCuaTui(id, title, artist, q);
        return null;
    }

    public static String[] resolveStreamForService(String source, String id, String title, String artist) {
        try {
            OnlineMusicPlugin helper = new OnlineMusicPlugin();
            JSObject res = helper.resolveTrackInternal(
                    source == null ? "" : source,
                    id == null ? "" : id,
                    title == null ? "" : title,
                    artist == null ? "" : artist,
                    "320"
            );
            if (res != null) {
                String u = res.getString("streamUrl", "");
                String ua = res.getString("userAgent", UA_DESKTOP);
                String lrc = res.getString("lyricsText", "");
                if (u != null && !u.isEmpty()) {
                    return new String[]{
                            u,
                            ua == null ? UA_DESKTOP : ua,
                            lrc == null ? "" : lrc
                    };
                }
            }
        } catch (Exception ignored) {
        }
        return new String[]{"", UA_DESKTOP, ""};
    }

    public static String resolveStreamUrlBlocking(String source, String id, String title, String artist) {
        return resolveStreamForService(source, id, title, artist)[0];
    }

    private static AutoBridge.TrackEntry jsObjToTrackEntry(JSObject o) {
        if (o == null) return null;
        AutoBridge.TrackEntry t = new AutoBridge.TrackEntry();
        t.id = o.optString("id", "");
        t.source = o.optString("source", "");
        t.externalId = o.optString("externalId", "");
        t.title = o.optString("title", "");
        t.artist = o.optString("artist", "");
        t.album = o.optString("album", "");
        t.durationMs = o.optLong("durationMs", 0L);
        t.artworkUrl = o.optString("artworkUrl", "");
        t.uri = "";
        if (t.id.isEmpty() || t.title.isEmpty()) return null;
        return t;
    }

    private static OnlinePlaylistEntry jsObjToPlaylistEntry(JSObject o) {
        if (o == null) return null;
        OnlinePlaylistEntry p = new OnlinePlaylistEntry();
        p.id = o.optString("id", "");
        p.source = o.optString("source", "");
        p.externalId = o.optString("externalId", "");
        p.title = o.optString("title", "");
        p.subtitle = o.optString("subtitle", "");
        p.artworkUrl = o.optString("artworkUrl", "");
        if (p.externalId.isEmpty() || p.title.isEmpty()) return null;
        return p;
    }

    public static OnlineExploreBundle exploreForService(String source) {
        String src = (source == null || source.trim().isEmpty()) ? "all" : source.trim().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        CachedExplore cached = SERVICE_EXPLORE_CACHE.get(src);
        if (cached != null && now - cached.atMs < SERVICE_CACHE_TTL_MS) {
            return cached.data;
        }
        OnlineExploreBundle bundle = new OnlineExploreBundle();
        try {
            OnlineMusicPlugin helper = new OnlineMusicPlugin();
            List<Callable<ExploreData>> tasks = new ArrayList<>();
            if ("all".equals(src) || "ytmusic".equals(src)) {
                tasks.add(helper::exploreYouTubeMusic);
            }
            if ("all".equals(src) || "zingmp3".equals(src)) {
                tasks.add(helper::exploreZingMp3);
            }
            if ("all".equals(src) || "nhaccuatui".equals(src)) {
                tasks.add(helper::exploreNhacCuaTui);
            }
            List<Future<ExploreData>> futures = pool.invokeAll(tasks);
            List<List<JSObject>> chartBuckets = new ArrayList<>();
            List<List<JSObject>> plBuckets = new ArrayList<>();
            for (Future<ExploreData> f : futures) {
                try {
                    ExploreData ed = f.get();
                    if (ed != null) {
                        if (!ed.charts.isEmpty()) chartBuckets.add(ed.charts);
                        if (!ed.playlists.isEmpty()) plBuckets.add(ed.playlists);
                    }
                } catch (Exception ignored) {
                }
            }
            int maxC = 0;
            for (List<JSObject> b : chartBuckets) maxC = Math.max(maxC, b.size());
            for (int i = 0; i < maxC && bundle.charts.size() < 45; i++) {
                for (List<JSObject> b : chartBuckets) {
                    if (i < b.size()) {
                        AutoBridge.TrackEntry te = jsObjToTrackEntry(b.get(i));
                        if (te != null) bundle.charts.add(te);
                    }
                }
            }
            int maxP = 0;
            for (List<JSObject> b : plBuckets) maxP = Math.max(maxP, b.size());
            for (int i = 0; i < maxP && bundle.playlists.size() < 28; i++) {
                for (List<JSObject> b : plBuckets) {
                    if (i < b.size()) {
                        OnlinePlaylistEntry pe = jsObjToPlaylistEntry(b.get(i));
                        if (pe != null) bundle.playlists.add(pe);
                    }
                }
            }
            if (!bundle.charts.isEmpty() || !bundle.playlists.isEmpty()) {
                SERVICE_EXPLORE_CACHE.put(src, new CachedExplore(now, bundle));
            }
        } catch (Exception ignored) {
        }
        return bundle;
    }

    public static List<AutoBridge.TrackEntry> playlistTracksForService(String source, String id) {
        String src = source == null ? "" : source.trim().toLowerCase(Locale.ROOT);
        String cleanId = id == null ? "" : id.trim();
        if (src.isEmpty() || cleanId.isEmpty()) return Collections.emptyList();
        String key = src + ":" + cleanId;
        long now = System.currentTimeMillis();
        CachedTracks cached = SERVICE_PLAYLIST_CACHE.get(key);
        if (cached != null && now - cached.atMs < SERVICE_CACHE_TTL_MS) {
            return new ArrayList<>(cached.list);
        }
        List<AutoBridge.TrackEntry> out = new ArrayList<>();
        try {
            OnlineMusicPlugin helper = new OnlineMusicPlugin();
            List<JSObject> raw;
            if ("ytmusic".equals(src)) raw = helper.fetchYouTubeMusicPlaylistTracks(cleanId);
            else if ("zingmp3".equals(src)) raw = helper.fetchZingPlaylistTracks(cleanId);
            else if ("nhaccuatui".equals(src)) raw = helper.fetchNctPlaylistTracks(cleanId);
            else raw = Collections.emptyList();
            for (JSObject o : raw) {
                AutoBridge.TrackEntry te = jsObjToTrackEntry(o);
                if (te != null) out.add(te);
            }
            if (!out.isEmpty()) {
                if (SERVICE_PLAYLIST_CACHE.size() > 24) SERVICE_PLAYLIST_CACHE.clear();
                SERVICE_PLAYLIST_CACHE.put(key, new CachedTracks(now, new ArrayList<>(out)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static List<AutoBridge.TrackEntry> searchTracksForService(String source, String query) {
        String src = (source == null || source.trim().isEmpty()) ? "all" : source.trim().toLowerCase(Locale.ROOT);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return Collections.emptyList();
        String key = src + ":" + q.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        CachedTracks cached = SERVICE_SEARCH_CACHE.get(key);
        if (cached != null && now - cached.atMs < SERVICE_CACHE_TTL_MS) {
            return new ArrayList<>(cached.list);
        }
        List<AutoBridge.TrackEntry> out = new ArrayList<>();
        try {
            OnlineMusicPlugin helper = new OnlineMusicPlugin();
            List<Callable<List<JSObject>>> tasks = new ArrayList<>();
            if ("all".equals(src) || "ytmusic".equals(src)) tasks.add(() -> helper.searchYouTubeMusic(q));
            if ("all".equals(src) || "zingmp3".equals(src)) tasks.add(() -> helper.searchZingMp3(q));
            if ("all".equals(src) || "nhaccuatui".equals(src)) tasks.add(() -> helper.searchNhacCuaTui(q));
            List<Future<List<JSObject>>> futures = pool.invokeAll(tasks);
            List<List<JSObject>> buckets = new ArrayList<>();
            for (Future<List<JSObject>> f : futures) {
                try {
                    buckets.add(f.get());
                } catch (Exception e) {
                    buckets.add(Collections.emptyList());
                }
            }
            int maxLen = 0;
            for (List<JSObject> b : buckets) maxLen = Math.max(maxLen, b.size());
            for (int i = 0; i < maxLen && out.size() < 40; i++) {
                for (List<JSObject> b : buckets) {
                    if (i < b.size()) {
                        AutoBridge.TrackEntry te = jsObjToTrackEntry(b.get(i));
                        if (te != null) out.add(te);
                    }
                }
            }
            if (!out.isEmpty()) {
                if (SERVICE_SEARCH_CACHE.size() > 24) SERVICE_SEARCH_CACHE.clear();
                SERVICE_SEARCH_CACHE.put(key, new CachedTracks(now, new ArrayList<>(out)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private JSObject fallbackAudioSearch(String title, String artist, String quality) {
        String q = (title + " " + artist).trim();
        List<JSObject> nct = searchNhacCuaTui(q);
        for (JSObject item : nct) {
            String st = item.getString("streamUrl", "");
            if (!st.isEmpty() && probeStreamUrl(st, UA_DESKTOP, "nhaccuatui")) {
                JSObject res = new JSObject();
                res.put("streamUrl", st);
                res.put("mimeType", "audio/mpeg");
                res.put("userAgent", UA_DESKTOP);
                return res;
            }
        }
        List<JSObject> ytm = searchYouTubeMusic(q);
        if (!ytm.isEmpty()) {
            return resolveYouTubeMusic(ytm.get(0).getString("externalId", ""), title, artist, quality);
        }
        return null;
    }

    private String fetchLrcLib(String title, String artist) {
        try {
            String q = URLEncoder.encode((title + " " + artist).trim(), "UTF-8");
            String raw = httpGetText("https://lrclib.net/api/search?q=" + q, UA_DESKTOP, null);
            if (raw == null) return "";
            JSONArray arr = new JSONArray(raw);
            String plain = "";
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String synced = o.optString("syncedLyrics", "");
                if (!synced.trim().isEmpty()) return synced.trim();
                String p = o.optString("plainLyrics", "");
                if (plain.isEmpty() && !p.trim().isEmpty()) plain = p.trim();
            }
            return plain;
        } catch (Exception e) {
            return "";
        }
    }

    private static String readRunsText(JSONObject flexCol) {
        if (flexCol == null) return "";
        JSONObject inner = flexCol.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
        if (inner == null) return "";
        JSONObject txt = inner.optJSONObject("text");
        if (txt == null) return "";
        JSONArray runs = txt.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject runObj = runs.optJSONObject(i);
            if (runObj != null) sb.append(runObj.optString("text", ""));
        }
        return sb.toString().trim();
    }

    private static long parseDurationMs(String s) {
        if (s == null || !s.contains(":")) return 0L;
        try {
            String[] parts = s.trim().split(":");
            long sec = 0L;
            for (String p : parts) {
                sec = sec * 60L + Long.parseLong(p.replaceAll("[^0-9]", ""));
            }
            return sec * 1000L;
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String sanitizeFilename(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", "_").replaceAll("\\s+", " ").trim();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static String httpGetText(String urlStr, String ua, Map<String, String> headers) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", ua);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpPostJson(String urlStr, String jsonBody, String ua, Map<String, String> headers) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("User-Agent", ua);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] downloadUrlBytes(String urlStr, String ua, String source) {
        HttpURLConnection conn = null;
        try {
            String curUrl = urlStr;
            for (int hop = 0; hop < 6; hop++) {
                URL parsed = new URL(curUrl);
                conn = (HttpURLConnection) parsed.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", ua);
                if ("nhaccuatui".equals(source)) conn.setRequestProperty("Referer", "https://www.nhaccuatui.com/");
                else if ("zingmp3".equals(source)) conn.setRequestProperty("Referer", "https://zingmp3.vn/");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || loc.isEmpty()) return null;
                    curUrl = new URL(parsed, loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream is = conn.getInputStream()) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = is.read(buf)) != -1) {
                        bos.write(buf, 0, r);
                    }
                    return bos.toByteArray();
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
