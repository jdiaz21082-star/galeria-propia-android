package com.galeria.propia;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Runs in Shizuku's shell/root process. It only touches shared-storage .nomedia markers. */
public class NomediaUserService extends INomediaService.Stub {
    private static final String[] ROOTS = {"/storage", "/mnt/media_rw"};
    private static final String[] MEDIA_EXTENSIONS = {
        ".jpg", ".jpeg", ".png", ".webp", ".heic", ".gif", ".dng", ".bmp", ".tif", ".tiff",
        ".mp4", ".mov", ".mkv", ".3gp", ".webm", ".m4v"
    };
    private final List<String> mediaCache = new ArrayList<>();

    @Override public synchronized String[] findNomedia() {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String root : ROOTS) walk(new File(root), false, found);
        return found.toArray(new String[0]);
    }

    @Override public synchronized String[] deleteNomedia(String[] paths) {
        ArrayList<String> removed = new ArrayList<>();
        if (paths == null) return new String[0];
        for (String path : paths) {
            if (path == null || !path.endsWith("/.nomedia")) continue;
            try {
                File file = new File(path).getCanonicalFile();
                String canonical = file.getPath();
                if (!isSharedStoragePath(canonical) || !".nomedia".equals(file.getName()) || !file.isFile()) continue;
                if (file.delete()) removed.add(canonical);
            } catch (Exception ignored) { }
        }
        mediaCache.clear();
        return removed.toArray(new String[0]);
    }

    @Override public synchronized String[] findMediaFiles(String[] folders, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 500) return new String[0];
        if (offset == 0) {
            LinkedHashSet<String> found = new LinkedHashSet<>();
            if (folders != null) {
                for (String folder : folders) {
                    if (folder == null) continue;
                    try {
                        File dir = new File(folder).getCanonicalFile();
                        if (isSharedStoragePath(dir.getPath()) && dir.isDirectory()) walk(dir, true, found);
                    } catch (Exception ignored) { }
                }
            }
            mediaCache.clear();
            mediaCache.addAll(found);
        }
        if (offset >= mediaCache.size()) return new String[0];
        int end = Math.min(mediaCache.size(), offset + limit);
        return mediaCache.subList(offset, end).toArray(new String[0]);
    }

    private void walk(File root, boolean mediaOnly, Set<String> result) {
        ArrayDeque<File> pending = new ArrayDeque<>();
        pending.push(root);
        Set<String> visited = new LinkedHashSet<>();
        while (!pending.isEmpty()) {
            File current = pending.pop();
            try {
                if (Files.isSymbolicLink(current.toPath())) continue;
                String canonical = current.getCanonicalPath();
                if (!isSharedStoragePath(canonical) || !visited.add(canonical)) continue;
                if (current.isDirectory()) {
                    File[] children = current.listFiles();
                    if (children == null) continue;
                    for (File child : children) {
                        if (child.isDirectory()) pending.push(child);
                        else if (mediaOnly ? isMediaFile(child.getName()) : ".nomedia".equals(child.getName())) {
                            result.add(child.getCanonicalPath());
                        }
                    }
                } else if (mediaOnly && isMediaFile(current.getName())) {
                    result.add(canonical);
                } else if (!mediaOnly && ".nomedia".equals(current.getName())) {
                    result.add(canonical);
                }
            } catch (Exception ignored) { }
        }
    }

    private boolean isSharedStoragePath(String path) {
        if (path == null) return false;
        for (String root : ROOTS) if (path.equals(root) || path.startsWith(root + File.separator)) return true;
        return false;
    }

    private boolean isMediaFile(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : MEDIA_EXTENSIONS) if (lower.endsWith(ext)) return true;
        return false;
    }
}
