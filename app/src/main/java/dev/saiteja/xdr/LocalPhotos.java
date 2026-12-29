package dev.saiteja.xdr;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.MediaStore.Images.Media;
import android.provider.MediaStore.Files.FileColumns;
import dev.saiteja.xdr.PhotoSelection.Photo;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Local JPEG lookups. All provider calls run on the worker thread. */
final class LocalPhotos {
    private static final String JPEG = "image/jpeg";
    private final Context context;
    private final ContentResolver resolver;

    LocalPhotos(Context context) {
        this.context = context;
        resolver = context.getContentResolver();
    }

    private static Uri imageUri(String volume, long id) {
        return ContentUris.withAppendedId(Media.getContentUri(volume), id);
    }

    Photo resolve(Uri picked, Set<String> volumes) throws IOException {
        Uri media = picked;
        if (DocumentsContract.isDocumentUri(context, picked)) {
            media = MediaStore.getMediaUri(context, picked);
        }
        if (media == null || !ContentResolver.SCHEME_CONTENT.equals(media.getScheme())
                || !MediaStore.AUTHORITY.equals(media.getAuthority())) {
            throw new IOException("No local gallery entry");
        }

        // Only numbered Images or Files rows qualify. Never infer an ID from a
        // filename, a cloud provider or the last segment of a Photo Picker URI.
        List<String> path = media.getPathSegments();
        boolean file = path.size() == 3 && "file".equals(path.get(1));
        boolean image = path.size() == 4 && "images".equals(path.get(1)) && "media".equals(path.get(2));
        if ((!file && !image) || media.getQuery() != null || media.getFragment() != null) {
            throw new IOException("Unsupported gallery URI");
        }
        long id = ContentUris.parseId(media);
        String[] columns = {Media._ID, Media.DISPLAY_NAME, Media.MIME_TYPE, Media.VOLUME_NAME};
        String filter = file ? FileColumns.MEDIA_TYPE + "=" + FileColumns.MEDIA_TYPE_IMAGE : null;
        try (Cursor c = resolver.query(media, columns, filter, null, null)) {
            if (c == null || !c.moveToFirst() || id < 0 || c.getLong(0) != id
                    || c.isNull(1) || !JPEG.equalsIgnoreCase(c.getString(2))) {
                throw new IOException("Not an accessible JPEG");
            }
            String volume = c.getString(3);
            if (volume == null || !volumes.contains(volume)
                    || !(volume.equals(path.get(0)) || MediaStore.VOLUME_EXTERNAL.equals(path.get(0)))) {
                throw new IOException("Missing local storage volume");
            }
            // Folder picks can grant access only to a Files row. Preview using
            // that grant, then ask Android to edit the corresponding Images row.
            return new Photo(imageUri(volume, id).toString(), c.getString(1), media.toString());
        }
    }

    static final class Album {
        final String volume, path, name;
        int count;

        Album(String volume, String path, String name) {
            this.volume = volume;
            this.path = path;
            this.name = name == null || name.isEmpty() ? "Other" : name;
        }

        String location() {
            String storage = MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume) ? "Internal storage" : volume;
            return path == null || path.isEmpty() ? storage : storage + " / " + path;
        }
    }

    List<Album> albums() throws IOException {
        List<Album> albums = new ArrayList<>();
        for (String volume : MediaStore.getExternalVolumeNames(context)) {
            Map<String, Album> folders = new LinkedHashMap<>();
            String[] columns = {Media.RELATIVE_PATH, Media.BUCKET_DISPLAY_NAME};
            try (Cursor c = resolver.query(Media.getContentUri(volume), columns,
                    Media.MIME_TYPE + "=?", new String[]{JPEG}, null)) {
                if (c == null) throw new IOException("Cannot read albums");
                while (c.moveToNext()) {
                    String path = c.getString(0);
                    Album album = folders.get(path);
                    if (album == null) {
                        album = new Album(volume, path, c.getString(1));
                        folders.put(path, album);
                    }
                    album.count++;
                }
            }
            albums.addAll(folders.values());
        }
        albums.sort(Comparator.comparing(a -> a.name, String.CASE_INSENSITIVE_ORDER));
        return albums;
    }

    // Fetch individual photos only after the user opens a specific album.
    List<Photo> load(Album album) throws IOException {
        List<Photo> photos = new ArrayList<>();
        String[] columns = {Media._ID, Media.DISPLAY_NAME};
        String where = Media.MIME_TYPE + "=? AND " + Media.RELATIVE_PATH
                + (album.path == null ? " IS NULL" : "=?");
        String[] args = album.path == null ? new String[]{JPEG} : new String[]{JPEG, album.path};
        try (Cursor c = resolver.query(Media.getContentUri(album.volume), columns, where, args,
                Media.DATE_TAKEN + " DESC")) {
            if (c == null) throw new IOException("Cannot read photos");
            while (c.moveToNext()) {
                if (!c.isNull(1)) {
                    photos.add(new Photo(imageUri(album.volume, c.getLong(0)).toString(), c.getString(1)));
                }
            }
        }
        return photos;
    }
}
