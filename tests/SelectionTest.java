package dev.saiteja.xdr;

import dev.saiteja.xdr.PhotoSelection.Photo;
import dev.saiteja.xdr.PhotoSelection.Result;
import java.util.List;

public class SelectionTest {
    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        PhotoSelection selected = new PhotoSelection();
        List<Photo> previews = selected.photos();
        check(previews.isEmpty(), "empty at launch");
        String uri = "content://media/external_primary/images/media/48";
        Photo folder = new Photo(uri, "IMG.jpg", "content://media/external_primary/file/48");
        Photo album = new Photo(uri, "IMG.jpg");
        Photo other = new Photo("content://media/1234-5678/images/media/48", "IMG.jpg");
        check(selected.add(folder) == Result.ADDED, "folder selection");
        check(selected.add(album) == Result.DUPLICATE, "one row through two providers");
        check(selected.contains(album), "checked in album");
        check(selected.add(other) == Result.ADDED, "same name and row ID on another volume");
        check(previews.equals(List.of(folder, other)), "preserve order and preview grant");
        PhotoSelection draft = selected.copy();
        check(draft.remove(album), "deselect in album");
        check(previews.size() == 2, "cancel leaves selection alone");
        selected.replaceWith(draft);
        check(previews.equals(List.of(other)), "commit album changes to preview");
        for (int i = 0; i < 199; i++) {
            check(selected.add(new Photo("image/" + i, i + ".jpg")) == Result.ADDED, "append across picks");
        }
        check(selected.isFull() && selected.size() == 200, "batch capacity");
        check(selected.copy().photos().equals(previews), "full batch survives album draft");
        check(selected.add(folder) == Result.FULL, "limit applies across pickers");
        check(selected.remove(other) && !selected.contains(other), "remove an individual photo");
        check(selected.add(folder) == Result.ADDED && previews.get(199) == folder, "reuse freed slot");
        selected.clear();
        check(previews.isEmpty() && selected.isEmpty(), "clear empties preview and conversion batch");
        System.out.println("All selection checks passed.");
    }
}
