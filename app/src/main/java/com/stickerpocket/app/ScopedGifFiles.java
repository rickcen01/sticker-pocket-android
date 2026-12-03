package com.stickerpocket.app;

import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read-only, descriptor-checked GIF scans shared by the two independently authorized services. */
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

    // Only the embedded public service supplies a group of fixed, shared-storage roots.
    List<String> publicFolders(String source) { return Collections.emptyList(); }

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
        List<String> folders = publicFolders(source);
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
            Scan scan = new Scan(storage, folders, publicSource, owner, animatedOnly, modifiedSinceMillis);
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
        Page page = new Page();
        int visitLimit = scan.examined + PAGE_VISITS;
        int blockLimit = scan.blocks + PAGE_BLOCKS;
        long deadline = SystemClock.elapsedRealtime() + PAGE_MS;
        while (!scan.trees.isEmpty() && page.ids.size() < PAGE_MATCHES
                && scan.examined < visitLimit && scan.blocks < blockLimit && SystemClock.elapsedRealtime() < deadline) {
            if (scan.pending != null) scan.probe(page);
            else scan.advance(page);
            if ((scan.examined >= MAX_VISITS && scan.pending == null)
                    || scan.matches.size() >= MAX_MATCHES || scan.blocks >= SCAN_BLOCKS) {
                scan.limited = true;
                if (scan.pending != null) scan.unverified++;
                scan.closeCursors();
            }
        }
        if (scan.trees.size() > 1) scan.trees.addLast(scan.trees.removeFirst());
        return page.asBundle(scan);
    }

    @Override public synchronized ParcelFileDescriptor openGif(String token, String id) {
        Scan scan = require(token);
        Candidate selected = scan.matches.get(id);
        if (selected == null) return null;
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
            if (!selected.sameFile(stat) || !gif(fd, stat)) return null;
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
        final long modifiedSince;
        // Each readable root owns a DFS stack. Counters, limits and candidate IDs belong to the whole scan.
        final ArrayDeque<ArrayDeque<Directory>> trees = new ArrayDeque<>();
        final List<String> unavailable = new ArrayList<>();
        final Set<Path> listed = new HashSet<>();
        final Map<String, Candidate> matches = new HashMap<>();
        long lastUsed = SystemClock.elapsedRealtime();
        int openedRoots, examined, skipped, unverified, blocks;
        Pending pending;
        boolean limited;

        Scan(Path storage, List<String> folders, boolean publicSource,
             int owner, boolean animatedOnly, long modifiedSince) throws IOException {
            displayRoot = publicSource ? storage : storage.resolve(folders.get(0));
            this.owner = owner;
            this.animatedOnly = animatedOnly;
            this.modifiedSince = modifiedSince;
            for (String folder : folders) {
                Path root = storage.resolve(folder);
                try {
                    ArrayDeque<Directory> stack = new ArrayDeque<>();
                    stack.push(new Directory(root, root));
                    trees.addLast(stack);
                    openedRoots++;
                } catch (IOException | SecurityException e) {
                    if (!publicSource) throw e;
                    unavailable.add(folder);
                }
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
                    if (stack.size() >= MAX_DEPTH) skipped++;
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
                        if ((modifiedSince == 0 || modifiedMillis(stat) >= modifiedSince) && gif(fd, stat)) {
                            Candidate candidate = new Candidate(path, stat);
                            if (animatedOnly) {
                                pending = new Pending(candidate, fd);
                                fd = null; // Kept across Binder pages, closed on completion or closeScan.
                            } else {
                                add(page, candidate);
                            }
                        }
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
                if (!pending.candidate.sameFile(Os.fstat(pending.fd.getFileDescriptor()))) throw new IOException();
                if (pending.reader.animated()) add(page, pending.candidate);
            } catch (IOException | ErrnoException | SecurityException e) {
                unverified++;
            }
            closeQuietly(pending);
            pending = null;
        }

        private void add(Page page, Candidate file) {
            if (!listed.add(file.path)) return;
            String id = UUID.randomUUID().toString();
            matches.put(id, file);
            page.add(id, file.path.getFileName().toString(), displayRoot.relativize(file.path).toString(), file.size, file.modified);
        }
    }

    private static final class Pending implements Closeable {
        final Candidate candidate;
        final ParcelFileDescriptor fd;
        final GifFrameProbe reader;

        Pending(Candidate candidate, ParcelFileDescriptor fd) {
            this.candidate = candidate;
            this.fd = fd;
            reader = new GifFrameProbe(new ParcelFileDescriptor.AutoCloseInputStream(fd));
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
                if (!OsConstants.S_ISDIR(Os.fstat(fd.getFileDescriptor()).st_mode)) {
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

    private static boolean gif(ParcelFileDescriptor fd, StructStat stat) throws IOException, ErrnoException {
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1
                || stat.st_size < 6 || stat.st_size > MAX_BYTES) return false;
        byte[] bytes = new byte[6];
        return Os.pread(fd.getFileDescriptor(), bytes, 0, bytes.length, 0) == bytes.length
                && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8'
                && (bytes[4] == '7' || bytes[4] == '9') && bytes[5] == 'a';
    }

    private static final class Candidate {
        final Path path;
        final long device, inode, size, modified, changed, modifiedNs, changedNs;

        Candidate(Path path, StructStat stat) {
            this.path = path;
            device = stat.st_dev;
            inode = stat.st_ino;
            size = stat.st_size;
            modified = modifiedMillis(stat);
            changed = stat.st_ctime;
            modifiedNs = Build.VERSION.SDK_INT >= 27 ? stat.st_mtim.tv_nsec : 0;
            changedNs = Build.VERSION.SDK_INT >= 27 ? stat.st_ctim.tv_nsec : 0;
        }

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
        final long[] sizes = new long[PAGE_MATCHES];
        final long[] modified = new long[PAGE_MATCHES];

        void add(String id, String name, String relative, long size, long modifiedMillis) {
            sizes[ids.size()] = size;
            modified[ids.size()] = modifiedMillis;
            ids.add(id);
            names.add(label(name, 150));
            // Preserve the source prefix as well as the filename on long paths.
            String path = label(relative, Integer.MAX_VALUE);
            paths.add(path.length() <= 240 ? path : path.substring(0, 70) + "…" + path.substring(path.length() - 169));
        }

        Bundle asBundle(Scan scan) {
            boolean done = scan.trees.isEmpty();
            String status;
            if (scan.openedRoots == 0) status = "所选来源的目录均不存在或不可读。";
            else if (scan.limited) status = "已到本次查找上限，目录尚未查完。";
            else if (!done) status = "本页已查完，可继续查找。";
            else if (scan.matches.isEmpty()) status = scan.animatedOnly || scan.modifiedSince > 0
                    ? "该目录中未找到符合筛选条件的 GIF 原件。" : "该目录中未找到可读的 GIF 原件。";
            else status = "已查完所选目录。";
            if (!scan.unavailable.isEmpty()) status += " 未能读取 " + String.join("、", scan.unavailable) + "。";
            if (scan.skipped > 0) status += " 已跳过受限、超大或无法检查的条目 " + scan.skipped + " 个。";
            if (scan.unverified > 0) status += " 有 " + scan.unverified + " 个 GIF 无法确认帧结构，已跳过。";
            Bundle data = new Bundle();
            data.putStringArrayList("ids", ids);
            data.putStringArrayList("names", names);
            data.putStringArrayList("relativePaths", paths);
            data.putLongArray("sizes", java.util.Arrays.copyOf(sizes, ids.size()));
            data.putLongArray("modified", java.util.Arrays.copyOf(modified, ids.size()));
            data.putBoolean("done", done);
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
