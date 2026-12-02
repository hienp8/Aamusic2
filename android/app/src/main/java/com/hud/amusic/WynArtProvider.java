package com.hud.amusic;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Read-only ContentProvider streaming the latest live HUD/speedometer JPEG directly from RAM
 * so Android Auto Coolwalk always reloads fresh artwork whenever the URI sequence increments.
 */
public class WynArtProvider extends ContentProvider {

    private static final PipeDataWriter<byte[]> JPEG_PIPE_WRITER = (output, uri, mimeType, opts, data) -> {
        if (data == null || data.length == 0) return;
        try (FileOutputStream fos = new FileOutputStream(output.getFileDescriptor())) {
            fos.write(data);
            fos.flush();
        } catch (Throwable ignored) {
        }
    };

    @Override
    public boolean onCreate() {
        if (getContext() != null) {
            AutoBridge.get().init(getContext());
        }
        return true;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        List<String> segs = uri.getPathSegments();
        if (segs != null && !segs.isEmpty()) {
            String kind = segs.get(0);
            if ("sq".equals(kind) || "band".equals(kind)) {
                return "image/jpeg";
            }
        }
        return null;
    }

    @Nullable
    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        if (mode == null || mode.contains("w") || mode.contains("t")) {
            throw new FileNotFoundException("Read-only provider");
        }
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.isEmpty()) {
            throw new FileNotFoundException("Invalid art URI");
        }
        String kind = segs.get(0);
        byte[] bytes;
        if ("band".equals(kind)) {
            bytes = AutoBridge.get().getWynBandJpegCopy();
            if (bytes == null || bytes.length == 0) {
                bytes = AutoBridge.get().getWynSquareJpegCopy();
            }
        } else if ("sq".equals(kind)) {
            bytes = AutoBridge.get().getWynSquareJpegCopy();
        } else {
            throw new FileNotFoundException("Unknown art kind");
        }
        if (bytes == null || bytes.length == 0) {
            throw new FileNotFoundException("No HUD frame available");
        }
        return openPipeHelper(uri, "image/jpeg", null, bytes, JPEG_PIPE_WRITER);
    }

    @Nullable
    @Override
    public Cursor query(
            @NonNull Uri uri,
            @Nullable String[] projection,
            @Nullable String selection,
            @Nullable String[] selectionArgs,
            @Nullable String sortOrder
    ) {
        return null;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(
            @NonNull Uri uri,
            @Nullable ContentValues values,
            @Nullable String selection,
            @Nullable String[] selectionArgs
    ) {
        return 0;
    }
}
