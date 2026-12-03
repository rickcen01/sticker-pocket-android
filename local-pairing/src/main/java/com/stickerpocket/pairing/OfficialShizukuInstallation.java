package com.stickerpocket.pairing;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Verifies the OS-installed native file against the official APK. Never accepts a caller's path. */
final class OfficialShizukuInstallation {
    private static final String PACKAGE = "moe.shizuku.privileged.api";
    // APK signer of https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0 (versionCode 1086).
    private static final String CERT_SHA256 =
            "268b5590e868fb08bae7e0ac413564cd1ff88f5ccff74af9dbd0dc918e30db30";
    private static final Pattern BASE = Pattern.compile(
            "/(?:data/app|mnt/expand/[a-fA-F0-9-]{36}/app)/(?:~~[A-Za-z0-9_+=-]+/)?"
                    + "moe\\.shizuku\\.privileged\\.api-[A-Za-z0-9_+=-]+/base\\.apk");
    private static final String INSTALL_ERROR =
            "无法核实官方 Shizuku 的安装文件。请打开官方管理器检查安装状态。";

    private OfficialShizukuInstallation() {}

    static PackageInfo trustedManager(PackageManager pm) throws IOException {
        PackageInfo info;
        try {
            info = pm.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException("未找到已安装的官方 Shizuku 管理器。");
        } catch (SecurityException denied) {
            throw new IOException(INSTALL_ERROR);
        }
        if (!PACKAGE.equals(info.packageName) || !officialSigner(info.signingInfo)) {
            throw new IOException("当前安装的 Shizuku 签名与官方发行版不符。");
        }
        if (!supportedVersion(info.versionName, info.getLongVersionCode())) {
            throw new IOException("请将官方 Shizuku 更新至 13.6.0 或更高版本。");
        }
        if (info.applicationInfo == null || !info.applicationInfo.enabled) throw new IOException(INSTALL_ERROR);
        return info;
    }

    static File verify(Context app) throws IOException {
        PackageManager pm = app.getPackageManager();
        PackageInfo info = trustedManager(pm);
        try {
            ApplicationInfo installed = info.applicationInfo;
            if (installed == null || !installed.enabled || installed.sourceDir == null
                    || installed.nativeLibraryDir == null || !BASE.matcher(installed.sourceDir).matches()) {
                throw new IOException(INSTALL_ERROR);
            }
            File base = new File(installed.sourceDir);
            File packageDir = base.getParentFile();
            File lib = new File(packageDir, "lib");
            File abiDir = new File(installed.nativeLibraryDir);
            String abi = apkAbi(abiDir.getName());
            if (abi == null || !lib.equals(abiDir.getParentFile())) throw new IOException(INSTALL_ERROR);

            File starter = new File(abiDir, "libshizuku.so");
            for (File dir : new File[] {packageDir, lib, abiDir}) checkInstallEntry(dir, true);
            checkInstallEntry(base, false);
            StructStat launcher = checkInstallEntry(starter, false);
            if ((launcher.st_mode & OsConstants.S_IXOTH) == 0) throw new IOException(INSTALL_ERROR);

            byte[] expected;
            try (InputStream file = new FileInputStream(starter)) { expected = digest(file); }
            String entry = "lib/" + abi + "/libshizuku.so";
            if (!sameApkEntry(base, entry, launcher.st_size, expected)) {
                boolean found = false;
                if (installed.splitSourceDirs != null) {
                    for (String path : installed.splitSourceDirs) {
                        File split = new File(path);
                        if (!packageDir.equals(split.getParentFile())
                                || !split.getName().matches("[a-zA-Z0-9._-]+\\.apk")) {
                            throw new IOException(INSTALL_ERROR);
                        }
                        checkInstallEntry(split, false);
                        if (sameApkEntry(split, entry, launcher.st_size, expected)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (!found) throw new IOException(INSTALL_ERROR);
            }
            if (!installed.sourceDir.equals(pm.getApplicationInfo(PACKAGE, 0).sourceDir)) {
                throw new IOException(INSTALL_ERROR);
            }
            return starter;
        } catch (IOException | ErrnoException | SecurityException | PackageManager.NameNotFoundException e) {
            throw new IOException(INSTALL_ERROR);
        }
    }

    private static boolean officialSigner(SigningInfo signingInfo) {
        if (signingInfo == null || signingInfo.hasMultipleSigners()) return false;
        Signature[] history = signingInfo.getSigningCertificateHistory();
        if (history == null) return false;
        for (Signature signer : history) {
            byte[] digest = sha256().digest(signer.toByteArray());
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest) {
                hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            if (CERT_SHA256.contentEquals(hex)) return true;
        }
        return false;
    }

    private static boolean supportedVersion(String version, long code) {
        if (code < 1086 || version == null) return false;
        String[] parts = version.split("\\.", 3);
        if (parts.length < 2) return false;
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            return major > 13 || (major == 13 && minor >= 6);
        } catch (NumberFormatException malformed) { return false; }
    }

    private static String apkAbi(String instructionSet) {
        switch (instructionSet) {
            case "arm": return "armeabi-v7a";
            case "arm64": return "arm64-v8a";
            case "x86": case "x86_64": case "riscv64": return instructionSet;
            default: return null;
        }
    }

    private static StructStat checkInstallEntry(File file, boolean directory)
            throws IOException, ErrnoException {
        if (!file.getPath().equals(file.getCanonicalPath())) throw new IOException(INSTALL_ERROR);
        StructStat stat = Os.lstat(file.getPath());
        boolean protectedOwner = stat.st_uid == 0 || stat.st_uid == 1000;
        boolean protectedGroup = stat.st_gid == 0 || stat.st_gid == 1000;
        boolean writable = (stat.st_mode & OsConstants.S_IWOTH) != 0
                || ((stat.st_mode & OsConstants.S_IWGRP) != 0 && !protectedGroup);
        boolean typeMatches = directory ? OsConstants.S_ISDIR(stat.st_mode) : OsConstants.S_ISREG(stat.st_mode);
        if (!protectedOwner || writable || file.canWrite() || !typeMatches) throw new IOException(INSTALL_ERROR);
        return stat;
    }

    private static boolean sameApkEntry(File apk, String path, long size, byte[] expected) throws IOException {
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry entry = zip.getEntry(path);
            if (entry == null) return false;
            if (entry.getSize() != size) throw new IOException(INSTALL_ERROR);
            try (InputStream contents = zip.getInputStream(entry)) {
                if (!MessageDigest.isEqual(expected, digest(contents))) throw new IOException(INSTALL_ERROR);
            }
            return true;
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static byte[] digest(InputStream input) throws IOException {
        MessageDigest hash = sha256();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) hash.update(buffer, 0, count);
        return hash.digest();
    }
}
