package dev.saiteja.xdr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The preview list is also the ordered batch. Album dialogs work on a private copy. */
final class PhotoSelection {
    static final int LIMIT = 200;

    // A document grant can differ from the volume-specific image URI used for edits.
    record Photo(String imageUri, String name, String previewUri) {
        Photo(String imageUri, String name) {
            this(imageUri, name, imageUri);
        }
    }

    enum Result { ADDED, DUPLICATE, FULL }

    private final ArrayList<Photo> items = new ArrayList<>();
    private final List<Photo> view = Collections.unmodifiableList(items);

    List<Photo> photos() { return view; }
    int size() { return items.size(); }
    boolean isFull() { return size() >= LIMIT; }
    boolean isEmpty() { return items.isEmpty(); }

    boolean contains(Photo photo) {
        for (Photo item : items) {
            if (item.imageUri().equals(photo.imageUri())) return true;
        }
        return false;
    }

    Result add(Photo photo) {
        if (contains(photo)) return Result.DUPLICATE;
        if (isFull()) return Result.FULL;
        items.add(photo);
        return Result.ADDED;
    }

    boolean remove(Photo photo) {
        return items.removeIf(item -> item.imageUri().equals(photo.imageUri()));
    }

    void clear() { items.clear(); }

    PhotoSelection copy() {
        PhotoSelection draft = new PhotoSelection();
        draft.items.addAll(items);
        return draft;
    }

    void replaceWith(PhotoSelection draft) {
        if (draft == this) return;
        items.clear();
        items.addAll(draft.items);
    }
}
