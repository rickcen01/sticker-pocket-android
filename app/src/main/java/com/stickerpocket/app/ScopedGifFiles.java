package com.stickerpocket.app;

import android.content.res.AssetFileDescriptor;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read-only, descriptor-checked image scans shared by the two independently authorized services. */
abstract class ScopedGifFiles extends IStickerFiles.Stub {
    private static final long MAX_BYTES = 40L * 1024 * 1024;
    private static final int MAX_DEPTH = 32, MAX_VISITS = 100_000, MAX_MATCHES = 1_000;
    private static final int PAGE_VISITS = 320, PAGE_MATCHES = 32;
    private static final long PAGE_MS = 350, IDLE_MS = 15 * 60_000;
    private static final int PAGE_BLOCKS = 16_384, SCAN_BLOCKS = 8_000_000;
    private final Map<String, Scan> sessions = new HashMap<>();

    private final int clientUid;

    ScopedGifFiles(int clientUid) { this.clientUid = clientUid; }

    abstract String sourceFolder(String source);

    // Each backend resolves only its fixed source identifiers.
    List<String> publicFolders(String source) { return Collections.emptyList(); }

    boolean includesOriginalImages(String source) { return ChatMediaSource.forOriginals(source) != null; }
    boolean includesCachedAnimations(String source) { return ChatMediaSource.forCache(source) != null; }

    private void checkCaller() {
        if (clientUid >= 0 && Binder.getCallingUid() != clientUid) {
            throw new SecurityException("此服务仅供本机已授权的表情口袋使用。");
        }
    }

    @Override public synchronized String startScan(String source) {
        return startFilteredScan(source, false, 0);
    }

    @Override public synchronized String startFilteredScan(String source, boolean animatedOnly, long modifiedSinceMillis) {
        checkCaller();
        if (modifiedSinceMillis < 0) throw new IllegalArgumentException("请选择有效的起始时间。");
        boolean allDouyin = ChatMediaSource.DOUYIN_ALL.equals(source);
        List<String> folders = allDouyin ? ChatMediaSource.douyinImageFolders() : publicFolders(source);
        boolean publicSource = !folders.isEmpty();
        if (!publicSource) folders = Collections.singletonList(sourceFolder(source));
        int owner = Binder.getCallingUid();
        if (!UserHandle.getUserHandleForUid(owner).equals(Process.myUserHandle())) {
            throw new IllegalStateException("当前 Shizuku 与表情口袋位于不同的安卓用户空间。");
        }
        expire();
        if (sessions.size() >= 3) throw new IllegalStateException("已有查找正在进行，请关闭其他查找页面后再试。");
        try {
            // This system-managed alias selects this Android user's primary shared storage.
            // A UserService is not an Android app process and has no usable StorageManager context.
            Path storage = Paths.get("/sdcard").toRealPath();
            OriginalImage.Search mode;
            if (allDouyin || ChatMediaSource.DOUYIN.originals.id.equals(source)) mode = OriginalImage.Search.ALL_DOUYIN_IMAGES;
            else if (includesOriginalImages(source)) mode = OriginalImage.Search.PUBLIC_ORIGINALS;
            else if (includesCachedAnimations(source)) mode = OriginalImage.Search.CACHED_ANIMATIONS;
            else mode = OriginalImage.Search.GIF_ONLY;
            Scan scan = new Scan(storage, folders, publicSource, mode, owner, animatedOnly, modifiedSinceMillis);
            String token = UUID.randomUUID().toString();
            sessions.put(token, scan);
            return token;
        } catch (IOException | SecurityException e) {
            if (publicSource) throw new IllegalStateException("共享存储暂不可读，请确认主用户已解锁后重试。");
            throw new IllegalStateException("该目录不存在，或系统未允许 Shizuku 读取。");
        }
    }

    @Override public synchronized Bundle nextPage(String token) {
        Scan scan = require(token);
        Page page = new Page(scan.mode != OriginalImage.Search.GIF_ONLY);
        int visitLimit = scan.examined + PAGE_VISITS;
        int blockLimit = scan.blocks + PAGE_BLOCKS;
        long deadline = SystemClock.elapsedRealtime() + PAGE_MS;
        while (!scan.trees.isEmpty() && page.ids.size() < PAGE_MATCHES
                && scan.examined < visitLimit && scan.blocks < blockLimit && SystemClock.elapsedRealtime() < deadline) {
            if (scan.pending != null) scan.probe(page);
            else scan.advance(page);
            if ((scan.examined >= MAX_VISITS && scan.pending == null)
                    || scan.recent == null && scan.matches.size() >= MAX_MATCHES || scan.blocks >= SCAN_BLOCKS) {
                scan.limited = true;
                if (scan.pending != null) scan.unverified++;
                scan.closeCursors();
            }
        }
        if (scan.trees.size() > 1) scan.trees.addLast(scan.trees.removeFirst());
        if (scan.trees.isEmpty() && scan.recent != null) {
            while (page.ids.size() < PAGE_MATCHES && scan.recent.size() > 0) scan.emit(page, scan.recent.take());
        }
        return page.asBundle(scan);
    }

    @Override public synchronized ParcelFileDescriptor openGif(String token, String id) {
        return openSelected(token, id, true);
    }

    @Override public synchronized ParcelFileDescriptor openOriginal(String token, String id) {
        return openSelected(token, id, false);
    }

    @Override public synchronized boolean copyOriginalTo(String token, String id, ParcelFileDescriptor destination) {
        // AIDL creates a receiver-side descriptor for a remote call; a direct local call borrows its input.
        boolean remote = Binder.getCallingPid() != Process.myPid();
        boolean resetOnFailure = false;
        try {
            Scan scan = require(token);
            Candidate selected = scan.matches.get(id);
            if (destination == null || !scan.mode.readsCachePng() || selected == null
                    || !OriginalImage.PNG.equals(selected.mime) || !selected.hasTrailer()
                    || selected.nativeDigest == null || selected.nativeLength <= 0 || selected.size > MAX_BYTES) return false;
            FileDescriptor output = destination.getFileDescriptor();
            StructStat target = Os.fstat(output);
            if (!OsConstants.S_ISREG(target.st_mode) || target.st_size != 0 || target.st_nlink != 0
                    || target.st_uid != scan.owner) return false;
            int flags = Os.fcntlInt(output, OsConstants.F_GETFL, 0);
            if ((flags & OsConstants.O_ACCMODE) == OsConstants.O_RDONLY || (flags & OsConstants.O_APPEND) != 0) return false;
            try (ParcelFileDescriptor source = openCandidate(selected)) {
                if (source == null) return false;
                FileDescriptor input = source.getFileDescriptor();
                byte[] buffer = new byte[32 * 1024];
                MessageDigest digest = PngFrameProbe.sha256();
                long offset = 0;
                resetOnFailure = true;
                while (offset < selected.nativeLength) {
                    int request = (int) Math.min(buffer.length, selected.nativeLength - offset);
                    int count = Os.pread(input, buffer, 0, request, offset);
                    if (count <= 0) return false;
                    digest.update(buffer, 0, count);
                    int sent = 0;
                    while (sent < count) {
                        int n = Os.pwrite(output, buffer, sent, count - sent, offset + sent);
                        if (n <= 0) return false;
                        sent += n;
                    }
                    offset += count;
                }
                if (!selected.sameFile(Os.fstat(input)) || Os.fstat(output).st_size != selected.nativeLength
                        || !MessageDigest.isEqual(selected.nativeDigest, digest.digest())) return false;
            }
            resetOnFailure = false;
            return true;
        } catch (IOException | ErrnoException | SecurityException error) {
            return false;
        } finally {
            if (resetOnFailure) {
                try { Os.ftruncate(destination.getFileDescriptor(), 0); } catch (ErrnoException ignored) { }
            }
            if (remote) closeQuietly(destination);
        }
    }

    private ParcelFileDescriptor openSelected(String token, String id, boolean gifOnly) {
        Scan scan = require(token);
        Candidate selected = scan.matches.get(id);
        if (selected == null || selected.hasTrailer() || gifOnly && !OriginalImage.GIF.equals(selected.mime)) return null;
        // A thumbnail or an import can be the first reopen of a just-created shared file.
        // Retry a transient I/O failure once. A changed file must be selected in a fresh scan.
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return openCandidate(selected);
            } catch (SecurityException denied) {
                return null;
            } catch (IOException | ErrnoException unavailable) {
                // The descriptor is already closed; the next attempt rechecks the entire path.
            }
        }
        return null;
    }

    private static ParcelFileDescriptor openCandidate(Candidate selected) throws IOException, ErrnoException {
        ParcelFileDescriptor fd = null;
        try {
            fd = openExact(selected.path, selected.path);
            StructStat stat = Os.fstat(fd.getFileDescriptor());
            if (!selected.sameFile(stat) || !selected.mime.equals(contentType(fd, stat))) return null;
            ParcelFileDescriptor result = fd;
            fd = null;
            return result; // AIDL transfers this read-only descriptor to the caller.
        } finally {
            closeQuietly(fd);
        }
    }

    @Override public synchronized void closeScan(String token) {
        checkCaller();
        Scan scan = sessions.get(token);
        if (scan != null && scan.owner == Binder.getCallingUid()) {
            sessions.remove(token);
            scan.closeCursors();
        }
    }

    @Override public synchronized void destroy() {
        checkCaller();
        for (Scan scan : sessions.values()) scan.closeCursors();
        sessions.clear();
        System.exit(0); // Stops this dedicated UserService process as required by Shizuku.
    }

    private Scan require(String token) {
        checkCaller();
        expire();
        Scan scan = sessions.get(token);
        if (scan == null || scan.owner != Binder.getCallingUid()) {
            throw new IllegalStateException("本次查找已结束，请重新选择来源。");
        }
        scan.lastUsed = SystemClock.elapsedRealtime();
        return scan;
    }

    private void expire() {
        long cutoff = SystemClock.elapsedRealtime() - IDLE_MS;
        Iterator<Scan> iterator = sessions.values().iterator();
        while (iterator.hasNext()) {
            Scan scan = iterator.next();
            if (scan.lastUsed < cutoff) {
                scan.closeCursors();
                iterator.remove();
            }
        }
    }

    private static final class Scan {
        final Path displayRoot;
        final int owner;
        final boolean animatedOnly;
        final OriginalImage.Search mode;
        final long modifiedSince;
        // Each readable root owns a DFS stack. Counters, limits and candidate IDs belong to the whole scan.
        final ArrayDeque<ArrayDeque<Directory>> trees = new ArrayDeque<>();
        final List<String> unavailable = new ArrayList<>();
        final Set<Path> listed = new HashSet<>();
        final Map<String, Candidate> matches = new HashMap<>();
        final PngFrameProbe.FailureCounts apngFailures = new PngFrameProbe.FailureCounts();
        final RecentImageFiles<Candidate> recent;
        long lastUsed = SystemClock.elapsedRealtime();
        int openedRoots, examined, skipped, unverified, singleFrameApngs, blocks;
        Pending pending;
        boolean limited, depthLimited;

        Scan(Path storage, List<String> folders, boolean publicSource, OriginalImage.Search mode,
             int owner, boolean animatedOnly, long modifiedSince) throws IOException {
            displayRoot = publicSource ? storage : storage.resolve(folders.get(0));
            this.owner = owner;
            this.mode = mode;
            recent = mode != OriginalImage.Search.GIF_ONLY ? new RecentImageFiles<>(MAX_MATCHES,
                    Comparator.comparingLong((Candidate c) -> c.modifiedSeconds).thenComparingLong(c -> c.modifiedNs)
                            .reversed().thenComparing(c -> c.path)) : null;
            this.animatedOnly = animatedOnly;
            this.modifiedSince = modifiedSince;
            for (String folder : folders) {
                Directory directory = publicSource ? PublicMediaFolder.openAlbum(folder, mode == OriginalImage.Search.PUBLIC_ORIGINALS, spelling -> {
                    Path root = storage.resolve(spelling);
                    return new Directory(root, root);
                }) : new Directory(storage.resolve(folder), storage.resolve(folder));
                if (directory == null) {
                    unavailable.add(folder);
                    continue;
                }
                ArrayDeque<Directory> stack = new ArrayDeque<>();
                stack.push(directory);
                trees.addLast(stack);
                openedRoots++;
            }
        }

        void closeCursors() {
            closeQuietly(pending);
            pending = null;
            while (!trees.isEmpty()) {
                ArrayDeque<Directory> stack = trees.removeFirst();
                while (!stack.isEmpty()) stack.pop().close();
            }
        }

        void advance(Page page) {
            ArrayDeque<Directory> stack = trees.getFirst();
            Directory parent = stack.peek();
            String name;
            try {
                if (!parent.entries.hasNext()) {
                    stack.pop().close();
                    if (stack.isEmpty()) trees.removeFirst();
                    return;
                }
                name = parent.entries.next().getFileName().toString();
            } catch (DirectoryIteratorException | SecurityException e) {
                skipped++;
                stack.pop().close();
                if (stack.isEmpty()) trees.removeFirst();
                return;
            }
            examined++;
            Path path = parent.expected.resolve(name);
            Path entry = parent.fdPath.resolve(name);
            try {
                StructStat stat = Os.lstat(entry.toString());
                if (OsConstants.S_ISDIR(stat.st_mode)) {
                    if (stack.size() >= MAX_DEPTH) { skipped++; depthLimited = true; }
                    else stack.push(new Directory(entry, path));
                } else if (OsConstants.S_ISREG(stat.st_mode)) {
                    if (modifiedSince > 0 && modifiedMillis(stat) < modifiedSince) return;
                    if (stat.st_size > MAX_BYTES) {
                        skipped++;
                        return;
                    }
                    if (stat.st_size < 6) return;
                    ParcelFileDescriptor fd = openExact(entry, path);
                    try {
                        stat = Os.fstat(fd.getFileDescriptor());
                        if (modifiedSince > 0 && modifiedMillis(stat) < modifiedSince) return;
                        String mime = contentType(fd, stat);
                        if (!mode.accepts(mime, animatedOnly)) return;
                        Candidate candidate = new Candidate(path, stat, mime);
                        // Most cache PNGs are static. The frame reader can reject them at the
                        // first IDAT, before the system allocates and decodes a sampled bitmap.
                        boolean decodeAfterProbe = mode.readsCachePng()
                                && OriginalImage.PNG.equals(mime);
                        if (mode != OriginalImage.Search.GIF_ONLY && !decodeAfterProbe && !decodable(fd, candidate)) {
                            skipped++;
                            return;
                        }
                        if (mode.needsFrameStructure(mime, animatedOnly)) {
                            pending = new Pending(candidate, fd, decodeAfterProbe,
                                    mode == OriginalImage.Search.ALL_DOUYIN_IMAGES && !animatedOnly);
                            fd = null; // Kept across Binder pages, closed on completion or closeScan.
                        } else add(page, candidate);
                    } finally {
                        closeQuietly(fd);
                    }
                } else {
                    skipped++;
                }
            } catch (IOException | ErrnoException | SecurityException e) {
                skipped++;
            }
        }

        void probe(Page page) {
            try {
                // Bound both Binder occupancy and the total work an unusual file can trigger.
                for (int i = 0; i < 64 && !pending.reader.complete() && blocks < SCAN_BLOCKS; i++) {
                    blocks++;
                    pending.reader.step();
                }
                if (!pending.reader.complete()) return;
                if (!pending.sameFile()) {
                    throw new IOException();
                }
                pending.candidate.animated = pending.reader.animated();
                if (pending.decodeAfterProbe && (mode == OriginalImage.Search.CACHED_ANIMATIONS || animatedOnly)
                        && ((PngFrameProbe) pending.reader).singleFrameApng()) {
                    singleFrameApngs++;
                } else if (!mode.requiresMultipleFrames(pending.candidate.mime, animatedOnly) || pending.candidate.animated) {
                    if (pending.decodeAfterProbe) {
                        PngFrameProbe png = (PngFrameProbe) pending.reader;
                        long nativeLength = png.nativeLength();
                        if (nativeLength <= 0 || nativeLength > pending.candidate.size) throw new IOException();
                        pending.candidate.nativeLength = nativeLength;
                        pending.candidate.nativeDigest = png.nativeDigest();
                    }
                    if (pending.decodeAfterProbe && !decodable(pending.fd, pending.candidate)) skipped++;
                    else add(page, pending.candidate);
                }
            } catch (PngFrameProbe.InvalidAnimation invalid) {
                unverified++;
                if (mode.readsCachePng() && pending.sameFile()) {
                    apngFailures.add(invalid.reason);
                }
            } catch (IOException | ErrnoException | SecurityException e) {
                unverified++;
            }
            closeQuietly(pending);
            pending = null;
        }

        private void add(Page page, Candidate file) {
            if (recent != null) recent.offer(file);
            else emit(page, file);
        }

        private void emit(Page page, Candidate file) {
            if (!listed.add(file.path)) return;
            String id = UUID.randomUUID().toString();
            matches.put(id, file);
            page.add(id, file.path.getFileName().toString(), displayRoot.relativize(file.path).toString(), file);
        }
    }

    private static final class Pending implements Closeable {
        final Candidate candidate;
        final ParcelFileDescriptor fd;
        final FrameProbe reader;
        final boolean decodeAfterProbe;

        Pending(Candidate candidate, ParcelFileDescriptor fd, boolean decodeAfterProbe, boolean includeStill) {
            this.candidate = candidate;
            this.fd = fd;
            this.decodeAfterProbe = decodeAfterProbe;
            ParcelFileDescriptor.AutoCloseInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(fd);
            if (OriginalImage.WEBP.equals(candidate.mime)) reader = new WebpFrameProbe(input, candidate.size);
            else if (OriginalImage.PNG.equals(candidate.mime)) reader = new PngFrameProbe(input, candidate.size, decodeAfterProbe, includeStill);
            else reader = new GifFrameProbe(input);
        }

        boolean sameFile() {
            try { return candidate.sameFile(Os.fstat(fd.getFileDescriptor())); }
            catch (ErrnoException | SecurityException unavailable) { return false; }
        }

        @Override public void close() throws IOException { reader.close(); }
    }

    /** Keep directory descriptors pinned between pages. Child lookups stay anchored to their parent. */
    private static final class Directory implements Closeable {
        final Path expected, fdPath;
        final ParcelFileDescriptor fd;
        final DirectoryStream<Path> stream;
        final Iterator<Path> entries;

        Directory(Path entry, Path expected) throws IOException {
            this.expected = expected;
            fd = openExact(entry, expected);
            fdPath = descriptorPath(fd);
            try {
                StructStat stat = Os.fstat(fd.getFileDescriptor());
                if (!OsConstants.S_ISDIR(stat.st_mode)) {
                    throw new IOException();
                }
                stream = Files.newDirectoryStream(fdPath);
                entries = stream.iterator();
            } catch (ErrnoException e) {
                closeQuietly(fd);
                throw new IOException(e);
            } catch (IOException | RuntimeException e) {
                closeQuietly(fd);
                throw e;
            }
        }

        @Override public void close() {
            closeQuietly(stream);
            closeQuietly(fd);
        }
    }

    /** Validate the actual opened object before inspecting any bytes, including after a rename. */
    private static ParcelFileDescriptor openExact(Path entry, Path expected) throws IOException {
        FileDescriptor raw = null;
        ParcelFileDescriptor fd = null;
        try {
            raw = Os.open(entry.toString(), OsConstants.O_RDONLY | OsConstants.O_CLOEXEC
                    | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
            fd = ParcelFileDescriptor.dup(raw);
            if (!expected.toString().equals(Os.readlink(descriptorPath(fd).toString()))) {
                throw new IOException();
            }
            ParcelFileDescriptor result = fd;
            fd = null;
            return result;
        } catch (ErrnoException e) {
            throw new IOException(e);
        } finally {
            closeQuietly(fd);
            if (raw != null) {
                try { Os.close(raw); } catch (ErrnoException ignored) { }
            }
        }
    }

    private static Path descriptorPath(ParcelFileDescriptor fd) {
        return Paths.get("/proc/self/fd/" + fd.getFd());
    }

    private static String contentType(ParcelFileDescriptor fd, StructStat stat) throws IOException, ErrnoException {
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1
                || stat.st_size < 6 || stat.st_size > MAX_BYTES) return null;
        byte[] prefix = new byte[(int) Math.min(OriginalImage.PREFIX_BYTES, stat.st_size)];
        if (Os.pread(fd.getFileDescriptor(), prefix, 0, prefix.length, 0) != prefix.length) return null;
        return OriginalImage.mime(prefix, prefix.length);
    }

    private static boolean decodable(ParcelFileDescriptor fd, Candidate candidate) throws ErrnoException, IOException {
        FileDescriptor descriptor = fd.getFileDescriptor();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        decode(fd, candidate, bounds);
        int largest = Math.max(bounds.outWidth, bounds.outHeight);
        if (!OriginalImage.matchesDecoder(candidate.mime, bounds.outMimeType) || bounds.outWidth <= 0 || bounds.outHeight <= 0
                || largest > 16_384 || (long) bounds.outWidth * bounds.outHeight > 40_000_000L) return false;
        BitmapFactory.Options scaled = new BitmapFactory.Options();
        scaled.inSampleSize = 1;
        while (largest / scaled.inSampleSize > 128) scaled.inSampleSize *= 2;
        Bitmap first = decode(fd, candidate, scaled);
        if (first == null) return false;
        first.recycle();
        Os.lseek(descriptor, 0, OsConstants.SEEK_SET);
        return candidate.sameFile(Os.fstat(descriptor));
    }

    private static Bitmap decode(ParcelFileDescriptor fd, Candidate candidate, BitmapFactory.Options options)
            throws IOException, ErrnoException {
        Os.lseek(fd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
        if (candidate.hasTrailer()) {
            try (AssetFileDescriptor original = new AssetFileDescriptor(ParcelFileDescriptor.dup(fd.getFileDescriptor()),
                         0, candidate.nativeLength);
                 InputStream stream = original.createInputStream()) {
                return BitmapFactory.decodeStream(stream, null, options);
            }
        }
        return BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, options);
    }

    private static final class Candidate {
        final Path path;
        final String mime;
        final long device, inode, size, modified, modifiedSeconds, changed, modifiedNs, changedNs;
        long nativeLength;
        boolean animated;
        byte[] nativeDigest;

        Candidate(Path path, StructStat stat, String mime) {
            this.path = path;
            this.mime = mime;
            device = stat.st_dev;
            inode = stat.st_ino;
            size = stat.st_size;
            nativeLength = size;
            modified = modifiedMillis(stat);
            modifiedSeconds = stat.st_mtime;
            changed = stat.st_ctime;
            modifiedNs = Build.VERSION.SDK_INT >= 27 ? stat.st_mtim.tv_nsec : 0;
            changedNs = Build.VERSION.SDK_INT >= 27 ? stat.st_ctim.tv_nsec : 0;
        }

        boolean hasTrailer() { return nativeLength < size; }

        boolean sameFile(StructStat stat) {
            return device == stat.st_dev && inode == stat.st_ino && size == stat.st_size
                    && modified == modifiedMillis(stat) && changed == stat.st_ctime
                    && (Build.VERSION.SDK_INT < 27 || (modifiedNs == stat.st_mtim.tv_nsec && changedNs == stat.st_ctim.tv_nsec));
        }
    }

    private static long modifiedMillis(StructStat stat) {
        long millis = stat.st_mtime * 1000L;
        return Build.VERSION.SDK_INT >= 27 ? millis + stat.st_mtim.tv_nsec / 1_000_000L : millis;
    }

    private static final class Page {
        final ArrayList<String> ids = new ArrayList<>(), names = new ArrayList<>(), paths = new ArrayList<>();
        final ArrayList<String> mimeTypes = new ArrayList<>();
        final ArrayList<String> pathKeys = new ArrayList<>();
        final ArrayList<String> parentPaths;
        final long[] sizes = new long[PAGE_MATCHES];
        final long[] nativeLengths = new long[PAGE_MATCHES];
        final boolean[] animated = new boolean[PAGE_MATCHES];
        final long[] modified = new long[PAGE_MATCHES];

        Page(boolean includeParents) {
            parentPaths = includeParents ? new ArrayList<>() : null;
        }

        void add(String id, String name, String relative, Candidate file) {
            sizes[ids.size()] = file.size;
            nativeLengths[ids.size()] = file.nativeLength;
            animated[ids.size()] = file.animated;
            modified[ids.size()] = file.modified;
            ids.add(id);
            mimeTypes.add(file.mime);
            pathKeys.add(RecentImageFiles.revisionKey(relative, file.device, file.inode, file.size,
                    file.modifiedSeconds, file.modifiedNs, file.changed, file.changedNs));
            names.add(label(name, 150));
            if (parentPaths != null) {
                int slash = relative.lastIndexOf('/');
                parentPaths.add(slash < 0 ? "" : relative.substring(0, slash));
            }
            // Preserve the source prefix as well as the filename on long paths.
            String path = label(relative, Integer.MAX_VALUE);
            paths.add(path.length() <= 240 ? path : path.substring(0, 70) + "…" + path.substring(path.length() - 169));
        }

        Bundle asBundle(Scan scan) {
            int remaining = scan.recent == null ? 0 : scan.recent.size();
            boolean done = scan.trees.isEmpty() && remaining == 0;
            boolean trimmed = scan.recent != null && scan.recent.trimmed;
            String status;
            if (scan.openedRoots == 0) status = "所选来源的目录均不存在或不可读。";
            else if (scan.limited) status = "已到本次查找上限，目录尚未查完。";
            else if (!done) status = "本页已查完，可继续查找。";
            else if (scan.matches.isEmpty() && scan.mode == OriginalImage.Search.CACHED_ANIMATIONS) status = "所选目录中没有符合条件的 GIF、多帧 WebP 或 APNG。";
            else if (scan.matches.isEmpty() && scan.mode == OriginalImage.Search.PUBLIC_ORIGINALS) status = "所选公开目录中没有符合条件的可读原图。";
            else if (scan.matches.isEmpty() && scan.mode == OriginalImage.Search.ALL_DOUYIN_IMAGES) status = "所选抖音目录中没有符合条件的原件。";
            else if (scan.matches.isEmpty()) status = scan.animatedOnly || scan.modifiedSince > 0
                    ? "该目录中未找到符合筛选条件的 GIF 原件。" : "该目录中未找到可读的 GIF 原件。";
            else status = "已查完所选目录。";
            if (!scan.unavailable.isEmpty()) status += " 未能读取 " + String.join("、", scan.unavailable) + "。";
            if (scan.skipped > 0) status += " 已跳过受限、超大或无法检查的条目 " + scan.skipped + " 个。";
            if (scan.unverified > 0) status += " 有 " + scan.unverified
                    + (scan.mode == OriginalImage.Search.GIF_ONLY ? " 个 GIF 无法确认帧结构，已跳过。" : " 个文件无法确认帧结构，已跳过。");
            status += scan.apngFailures.summary();
            if (scan.singleFrameApngs > 0) status += " 另有已验证的单帧 APNG " + scan.singleFrameApngs + " 个。";
            if (scan.depthLimited) status += " 超过目录层数上限，部分子目录尚未查完。";
            if (trimmed) status += " 仅显示已检查范围内修改时间最近的 " + MAX_MATCHES + " 项。";
            if (scan.mode == OriginalImage.Search.PUBLIC_ORIGINALS && scan.animatedOnly) status += " 动图筛选支持多帧 GIF、WebP 和 APNG。";
            Bundle data = new Bundle();
            data.putStringArrayList("ids", ids);
            data.putStringArrayList("names", names);
            data.putStringArrayList("relativePaths", paths);
            if (parentPaths != null) data.putStringArrayList("parentPaths", parentPaths);
            data.putStringArrayList("mimeTypes", mimeTypes);
            data.putStringArrayList("pathKeys", pathKeys);
            data.putLongArray("sizes", java.util.Arrays.copyOf(sizes, ids.size()));
            if (parentPaths != null) data.putLongArray("nativeLengths", java.util.Arrays.copyOf(nativeLengths, ids.size()));
            if (scan.mode == OriginalImage.Search.ALL_DOUYIN_IMAGES)
                data.putBooleanArray("animated", java.util.Arrays.copyOf(animated, ids.size()));
            data.putLongArray("modified", java.util.Arrays.copyOf(modified, ids.size()));
            data.putBoolean("done", done);
            data.putBoolean("snapshotComplete", done && scan.openedRoots > 0 && !scan.limited && !trimmed && !scan.depthLimited);
            data.putInt("found", scan.matches.size() + remaining);
            data.putString("status", status);
            data.putInt("examined", scan.examined);
            data.putInt("skipped", scan.skipped);
            data.putInt("unverified", scan.unverified);
            return data;
        }
    }

    private static String label(String value, int maxChars) {
        String clean = value.replaceAll("[\\p{Cc}\\p{Cf}]", "");
        return clean.length() <= maxChars ? clean : "…" + clean.substring(clean.length() - maxChars + 1);
    }

    private static void closeQuietly(Closeable handle) {
        if (handle != null) try { handle.close(); } catch (IOException ignored) { }
    }
}
