package com.stickerpocket.app;

final class LocalDocumentScope {
    private LocalDocumentScope() {}

    static boolean restricted(String id, boolean externalStorage, boolean scopedStorage) {
        if (id == null || id.isEmpty()) return true;
        String normalized = id.replace('\\', '/');
        for (String part : normalized.split("[/:]")) if ("..".equals(part)) return true;
        if (!externalStorage || !scopedStorage) return false;
        String relative = normalized.substring(normalized.indexOf(':') + 1);
        StringBuilder path = new StringBuilder();
        for (String part : relative.split("/")) {
            if (!part.isEmpty() && !part.equals(".")) path.append('/').append(part);
        }
        String folded = path.append('/').toString().toLowerCase(java.util.Locale.ROOT);
        return folded.startsWith("/android/data/") || folded.startsWith("/android/obb/");
    }
}
