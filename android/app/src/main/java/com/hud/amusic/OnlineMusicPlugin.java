package com.hud.amusic;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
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

    private final ExecutorService pool = Executors.newCachedThreadPool();

    @Override
    protected void handleOnDestroy() {
        pool.shutdownNow();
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

    @PluginMethod
    public void resolve(PluginCall call) {
        String source = call.getString("source", "");
        String id = call.getString("id", "");
        String title = call.getString("title", "");
        String artist = call.getString("artist", "");
        if (id.isEmpty()) {
            call.reject("MISSING_ID");
            return;
        }
        pool.execute(() -> {
            try {
                JSObject resolved = resolveTrackInternal(source, id, title, artist);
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

        pool.execute(() -> {
            try {
                String finalStream = streamUrl;
                String finalLyrics = lyricsText;
                String finalMime = mimeHint;
                String finalUa = uaHint;

                if (finalStream == null || finalStream.isEmpty()) {
                    JSObject res = resolveTrackInternal(source, id, title, artist);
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

                String cleanBase = sanitizeFilename((title + " - " + artist).trim());
                if (cleanBase.isEmpty()) cleanBase = "amusic_" + System.currentTimeMillis();
                String fileName = cleanBase + "." + ext;

                Uri savedUri = saveAudioFile(fileName, mime, audioBytes, title, artist, album, cleanBase, finalLyrics);
                if (savedUri == null) {
                    call.reject("SAVE_FAILED");
                    return;
                }

                JSObject ret = new JSObject();
                ret.put("uri", savedUri.toString());
                ret.put("name", fileName);
                ret.put("path", "/Music/Amusic/" + fileName);
                ret.put("mimeType", mime);
                ret.put("lrcText", finalLyrics == null ? "" : finalLyrics);
                ret.put("artworkUrl", artworkUrl == null ? "" : artworkUrl);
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
            String album,
            String cleanBase,
            String lyricsText
    ) {
        Context ctx = getContext();
        ContentResolver cr = ctx.getContentResolver();

        // 1) If user has a SAF music folder picked, save directly there (+ .lrc sidecar)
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
                        if (lyricsText != null && !lyricsText.trim().isEmpty()) {
                            try {
                                Uri lrcUri = DocumentsContract.createDocument(cr, parentDocUri, "text/plain", cleanBase + ".lrc");
                                if (lrcUri != null) {
                                    try (OutputStream los = cr.openOutputStream(lrcUri)) {
                                        if (los != null) {
                                            los.write(lyricsText.getBytes(StandardCharsets.UTF_8));
                                            los.flush();
                                        }
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        return fileUri;
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // 2) Save via MediaStore Audio (Music/Amusic) on Android 10+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Audio.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Audio.Media.TITLE, title);
                cv.put(MediaStore.Audio.Media.ARTIST, artist);
                cv.put(MediaStore.Audio.Media.ALBUM, album);
                cv.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Amusic");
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

        // 3) Legacy public Music/Amusic file write
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Amusic");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(audioBytes);
                fos.flush();
            }
            if (lyricsText != null && !lyricsText.trim().isEmpty()) {
                try (FileOutputStream lfos = new FileOutputStream(new File(dir, cleanBase + ".lrc"))) {
                    lfos.write(lyricsText.getBytes(StandardCharsets.UTF_8));
                    lfos.flush();
                } catch (Exception ignored) {
                }
            }
            return Uri.fromFile(f);
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== YOUTUBE MUSIC ====================

    private List<JSObject> searchYouTubeMusic(String query) {
        List<JSObject> out = new ArrayList<>();
        try {
            JSONObject body = new JSONObject();
            JSONObject ctx = new JSONObject();
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB_REMIX");
            client.put("clientVersion", "1.20241127.01.00");
            client.put("hl", "vi");
            client.put("gl", "VN");
            ctx.put("client", client);
            body.put("context", ctx);
            body.put("query", query);
            body.put("params", "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D");

            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/json");
            headers.put("Origin", "https://music.youtube.com");
            headers.put("Referer", "https://music.youtube.com/");
            String raw = httpPostJson("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), UA_DESKTOP, headers);
            if (raw == null) return out;

            JSONObject root = new JSONObject(raw);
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
                    JSONObject renderer = itemWrap != null ? itemWrap.optJSONObject("musicResponsiveListItemRenderer") : null;
                    if (renderer == null) continue;
                    String videoId = "";
                    JSONObject pid = renderer.optJSONObject("playlistItemData");
                    if (pid != null) videoId = pid.optString("videoId", "");
                    if (videoId.isEmpty()) continue;

                    JSONArray flex = renderer.optJSONArray("flexColumns");
                    String title = flex != null && flex.length() > 0 ? readRunsText(flex.optJSONObject(0)) : "";
                    String sub = flex != null && flex.length() > 1 ? readRunsText(flex.optJSONObject(1)) : "";
                    String[] parts = sub.split("•");
                    String artist = parts.length > 0 ? parts[0].trim() : "";
                    String album = parts.length > 2 ? parts[1].trim() : "";
                    long durationMs = parseDurationMs(parts.length > 0 ? parts[parts.length - 1].trim() : "");

                    String thumb = "";
                    JSONObject tr = renderer.optJSONObject("thumbnail");
                    JSONObject mtr = tr != null ? tr.optJSONObject("musicThumbnailRenderer") : null;
                    JSONObject tObj = mtr != null ? mtr.optJSONObject("thumbnail") : null;
                    JSONArray thumbs = tObj != null ? tObj.optJSONArray("thumbnails") : null;
                    if (thumbs != null && thumbs.length() > 0) {
                        JSONObject lastThumb = thumbs.optJSONObject(thumbs.length() - 1);
                        if (lastThumb != null) {
                            thumb = lastThumb.optString("url", "");
                            if (thumb.contains("=w120-h120")) {
                                thumb = thumb.replace("=w120-h120", "=w544-h544");
                            }
                        }
                    }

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
                    out.add(item);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private JSObject resolveYouTubeMusic(String videoId, String title, String artist) {
        JSObject out = new JSObject();
        try {
            JSONObject body = new JSONObject();
            JSONObject ctx = new JSONObject();
            JSONObject client = new JSONObject();
            client.put("clientName", "ANDROID_VR");
            client.put("clientVersion", "1.60.19");
            client.put("deviceMake", "Oculus");
            client.put("deviceModel", "Quest 3");
            client.put("osName", "Android");
            client.put("osVersion", "12L");
            client.put("androidSdkVersion", 32);
            client.put("hl", "vi");
            client.put("gl", "VN");
            ctx.put("client", client);
            body.put("context", ctx);
            body.put("videoId", videoId);
            body.put("racyCheckOk", true);
            body.put("contentCheckOk", true);

            Map<String, String> hdrs = new HashMap<>();
            hdrs.put("Content-Type", "application/json");
            String raw = httpPostJson("https://music.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), UA_ANDROID_VR, hdrs);
            if (raw != null) {
                JSONObject j = new JSONObject(raw);
                JSONObject sd = j.optJSONObject("streamingData");
                if (sd != null) {
                    JSONArray adaptive = sd.optJSONArray("adaptiveFormats");
                    String bestUrl = "";
                    String bestMime = "audio/mp4";
                    int bestBitrate = -1;
                    boolean bestIsMp4 = false;
                    if (adaptive != null) {
                        for (int i = 0; i < adaptive.length(); i++) {
                            JSONObject f = adaptive.optJSONObject(i);
                            if (f == null) continue;
                            String mt = f.optString("mimeType", "");
                            String url = f.optString("url", "");
                            if (!mt.startsWith("audio/") || url.isEmpty()) continue;
                            boolean isMp4 = mt.contains("audio/mp4");
                            int br = f.optInt("bitrate", 0);
                            if (bestUrl.isEmpty() || (isMp4 && !bestIsMp4) || (isMp4 == bestIsMp4 && br > bestBitrate)) {
                                bestUrl = url;
                                bestMime = mt.split(";")[0].trim();
                                bestBitrate = br;
                                bestIsMp4 = isMp4;
                            }
                        }
                    }
                    if (!bestUrl.isEmpty()) {
                        out.put("streamUrl", bestUrl);
                        out.put("mimeType", bestMime);
                        out.put("userAgent", UA_ANDROID_VR);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Piped fallback if ANDROID_VR failed
        if (out.getString("streamUrl", "").isEmpty()) {
            try {
                String pRaw = httpGetText("https://api.piped.private.coffee/streams/" + URLEncoder.encode(videoId, "UTF-8"), UA_DESKTOP, null);
                if (pRaw != null) {
                    JSONObject pj = new JSONObject(pRaw);
                    JSONArray streams = pj.optJSONArray("audioStreams");
                    if (streams != null) {
                        String bestUrl = "";
                        String bestMime = "audio/mp4";
                        int bestBitrate = -1;
                        for (int i = 0; i < streams.length(); i++) {
                            JSONObject st = streams.optJSONObject(i);
                            if (st == null) continue;
                            String url = st.optString("url", "");
                            String mt = st.optString("mimeType", "audio/mp4");
                            int br = st.optInt("bitrate", 0);
                            if (!url.isEmpty() && br > bestBitrate) {
                                bestUrl = url;
                                bestMime = mt;
                                bestBitrate = br;
                            }
                        }
                        if (!bestUrl.isEmpty()) {
                            out.put("streamUrl", bestUrl);
                            out.put("mimeType", bestMime);
                            out.put("userAgent", UA_DESKTOP);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Cross-source audio fallback if YouTube Music returns LOGIN_REQUIRED
        if (out.getString("streamUrl", "").isEmpty() && !title.isEmpty()) {
            String cleaned = title.replaceAll("(?i)\\s*[\\[(][^)\\]]*(official|mv|video|lyric|audio|live|hd|4k)[^)\\]]*[\\])]", "").trim();
            String qStr = ((cleaned.isEmpty() ? title : cleaned) + " " + artist).trim();
            List<JSObject> nct = searchNhacCuaTui(qStr);
            for (JSObject item : nct) {
                String st = item.getString("streamUrl", "");
                if (!st.isEmpty()) {
                    out.put("streamUrl", st);
                    out.put("mimeType", "audio/mpeg");
                    out.put("userAgent", UA_DESKTOP);
                    break;
                }
            }
            if (out.getString("streamUrl", "").isEmpty()) {
                List<JSObject> zHits = searchZingMp3(qStr);
                if (!zHits.isEmpty()) {
                    String zId = zHits.get(0).getString("externalId", "");
                    if (!zId.isEmpty()) {
                        Map<String, String> zp = new HashMap<>();
                        zp.put("id", zId);
                        JSONObject zRes = callZingApi("/api/v2/song/get/streaming", zp);
                        if (zRes != null && zRes.optInt("err", -1) == 0) {
                            JSONObject zd = zRes.optJSONObject("data");
                            if (zd != null) {
                                String s320 = zd.optString("320", "");
                                String s128 = zd.optString("128", "");
                                String chosen = s320.startsWith("http") ? s320 : (s128.startsWith("http") ? s128 : "");
                                if (!chosen.isEmpty()) {
                                    out.put("streamUrl", chosen);
                                    out.put("mimeType", "audio/mpeg");
                                    out.put("userAgent", UA_DESKTOP);
                                }
                            }
                        }
                    }
                }
            }
        }

        // Try LRCLIB synced lyrics
        if (!title.isEmpty()) {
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
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String id = it.optString("encodeId", "");
                if (id.isEmpty()) continue;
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
                out.add(obj);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private JSObject resolveZingMp3(String id, String title, String artist) {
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
                    String chosen = (!s320.isEmpty() && !"VIP".equalsIgnoreCase(s320)) ? s320
                            : ((!s128.isEmpty() && !"VIP".equalsIgnoreCase(s128)) ? s128 : "");
                    if (chosen.startsWith("http")) {
                        out.put("streamUrl", chosen);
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
            JSObject fb = fallbackAudioSearch(title, artist);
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

    private List<JSObject> searchNhacCuaTui(String query) {
        List<JSObject> out = new ArrayList<>();
        try {
            String url = "https://www.nhaccuatui.com/tim-kiem/bai-hat?q=" + URLEncoder.encode(query, "UTF-8");
            String html = httpGetText(url, UA_DESKTOP, null);
            if (html == null) return out;
            Matcher m = NUXT_DATA_RE.matcher(html);
            if (!m.find()) return out;
            JSONArray pool = new JSONArray(m.group(1));

            Set<String> seenKeys = new HashSet<>();
            for (int i = 0; i < pool.length() && out.size() < 15; i++) {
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

                String bestStream = extractBestNctStream(pool, raw.opt("streamURL"));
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

    private String extractBestNctStream(JSONArray pool, Object streamRef) {
        Object resolved = nuxtDeref(pool, streamRef, 0);
        if (!(resolved instanceof JSONArray)) return "";
        JSONArray arr = (JSONArray) resolved;
        String fallback = "";
        for (int i = 0; i < arr.length(); i++) {
            Object entryObj = nuxtDeref(pool, arr.opt(i), 0);
            if (!(entryObj instanceof JSONObject)) continue;
            JSONObject entry = (JSONObject) entryObj;
            String st = String.valueOf(nuxtDeref(pool, entry.opt("stream"), 0));
            String dl = String.valueOf(nuxtDeref(pool, entry.opt("download"), 0));
            String url = st.startsWith("http") ? st : (dl.startsWith("http") ? dl : "");
            if (url.isEmpty()) continue;
            if (url.contains("_hq.mp3")) return url;
            if (fallback.isEmpty()) fallback = url;
        }
        return fallback;
    }

    private JSObject resolveNhacCuaTui(String key, String title, String artist) {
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
                                    stream = extractBestNctStream(pool, o.opt("streamURL"));
                                }
                            }
                        }
                    }
                    if (!stream.isEmpty()) {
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
        if (out.getString("lyricsText", "").isEmpty() && !title.isEmpty()) {
            String lrc = fetchLrcLib(title, artist);
            if (!lrc.isEmpty()) out.put("lyricsText", lrc);
        }
        return out;
    }

    // ==================== SHARED HELPERS ====================

    private JSObject resolveTrackInternal(String source, String id, String title, String artist) {
        if ("ytmusic".equals(source)) return resolveYouTubeMusic(id, title, artist);
        if ("zingmp3".equals(source)) return resolveZingMp3(id, title, artist);
        if ("nhaccuatui".equals(source)) return resolveNhacCuaTui(id, title, artist);
        return null;
    }

    private JSObject fallbackAudioSearch(String title, String artist) {
        String q = (title + " " + artist).trim();
        List<JSObject> nct = searchNhacCuaTui(q);
        for (JSObject item : nct) {
            String st = item.getString("streamUrl", "");
            if (!st.isEmpty()) {
                JSObject res = new JSObject();
                res.put("streamUrl", st);
                res.put("mimeType", "audio/mpeg");
                res.put("userAgent", UA_DESKTOP);
                return res;
            }
        }
        List<JSObject> ytm = searchYouTubeMusic(q);
        if (!ytm.isEmpty()) {
            return resolveYouTubeMusic(ytm.get(0).getString("externalId", ""), title, artist);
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
