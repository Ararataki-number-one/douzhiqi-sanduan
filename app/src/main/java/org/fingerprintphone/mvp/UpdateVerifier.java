package org.fingerprintphone.mvp;

import android.Manifest;
import android.app.admin.DeviceAdminReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.res.XmlResourceParser;
import android.net.Uri;
import android.os.Build;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class UpdateVerifier {
    private static final long MAX_APK_BYTES = 128L * 1024 * 1024;
    private static final long MAX_EXPANDED_BYTES = 512L * 1024 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MIN_WHOLE_APK_SIGNING_VERSION = 2;
    private static final long STAGE_LIFETIME_MILLIS = 24L * 60 * 60 * 1000;
    private static final String LEGACY_ADMIN = "org.fingerprintphone.mvp.ProfileAdminReceiver";
    private static final int CANDIDATE_FLAGS = PackageManager.GET_SIGNING_CERTIFICATES
            | PackageManager.GET_RECEIVERS | PackageManager.GET_META_DATA
            | PackageManager.MATCH_DISABLED_COMPONENTS;

    private UpdateVerifier() {}

    static Artifact stage(Context context, Uri source) throws Rejection {
        if (source == null || !ContentResolver.SCHEME_CONTENT.equals(source.getScheme())
                || source.getHost() == null) {
            throw new Rejection("请选择设备中的本地 APK 文件。");
        }
        if (source.getUserInfo() != null) {
            throw new Rejection("请选择当前 Android 资料内的升级 APK。");
        }
        return stageApk(context, () -> context.getContentResolver().openInputStream(source), null);
    }

    static Artifact stageDownloaded(Context context, InputStream download, String expectedSha256) throws Rejection {
        if (expectedSha256 == null || !expectedSha256.matches("(?i)[a-f0-9]{64}")) {
            throw new Rejection("GitHub 发布资产的 SHA-256 格式无效。");
        }
        return stageApk(context, () -> download, expectedSha256);
    }

    private static Artifact stageApk(Context context, ApkInput source, String expectedSha256) throws Rejection {
        File temporary = null;
        try {
            File directory = privateStageDirectory(context);
            Files.createDirectories(directory.toPath());
            removeExpiredFiles(directory);
            temporary = Files.createTempFile(directory.toPath(), "pending-", ".apk").toFile();
            String sha256;
            try (InputStream input = source.open();
                 OutputStream output = Files.newOutputStream(temporary.toPath())) {
                if (input == null) throw new IOException("No APK input");
                sha256 = transfer(input, output, MAX_APK_BYTES);
            }
            if (expectedSha256 != null && !expectedSha256.equalsIgnoreCase(sha256)) {
                throw new Rejection("下载的 APK 与 GitHub 发布资产的 SHA-256 不一致。");
            }
            verifyZip(temporary);
            PackageInfo candidate = inspectCandidate(context, temporary);

            File verified = new File(directory, UUID.randomUUID() + ".apk");
            Files.move(temporary.toPath(), verified.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return new Artifact(verified, candidate.versionName, candidate.getLongVersionCode(), sha256);
        } catch (PackageManager.NameNotFoundException failure) {
            throw new Rejection("无法读取当前安装的版本和签名。");
        } catch (IOException | RuntimeException failure) {
            throw new Rejection("无法读取升级包，或文件已损坏。");
        } finally {
            remove(temporary);
        }
    }

    @FunctionalInterface
    private interface ApkInput {
        InputStream open() throws IOException;
    }

    static void recheck(Context context, Artifact ready) throws Rejection {
        try {
            try (InputStream apk = Files.newInputStream(ready.file().toPath())) {
                String digest = transfer(apk, null, MAX_APK_BYTES);
                if (!ready.sha256().equals(digest)) {
                    throw new Rejection("已验证的文件有变动。请重新选择。");
                }
            }
            PackageInfo actual = inspectCandidate(context, ready.file());
            if (actual.getLongVersionCode() != ready.versionCode()) throw new Rejection("待安装版本已变化，请重新选择。");
        } catch (IOException | PackageManager.NameNotFoundException | RuntimeException failure) {
            throw new Rejection("已验证的文件无法读取。请重新选择。");
        }
    }

    private static PackageInfo inspectCandidate(Context context, File file)
            throws Rejection, PackageManager.NameNotFoundException {
        PackageInfo installed = installedPackage(context, PackageManager.GET_SIGNING_CERTIFICATES);
        PackageManager packages = context.getPackageManager();
        PackageInfo candidate = packages.getPackageArchiveInfo(file.getAbsolutePath(), CANDIDATE_FLAGS);
        verifyCandidate(installed, candidate);
        verifyAdminReceiver(packages, file, candidate);
        return candidate;
    }

    private static void verifyCandidate(PackageInfo installed, PackageInfo candidate)
            throws Rejection {
        if (candidate == null || candidate.applicationInfo == null || candidate.signingInfo == null) {
            throw new Rejection("APK 无法解析，或完整签名验证失败。");
        }
        if (!installed.packageName.equals(candidate.packageName)) {
            throw new Rejection("APK 包名与指纹手机不一致。");
        }
        if (candidate.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT
                || candidate.applicationInfo.targetSdkVersion < installed.applicationInfo.targetSdkVersion) {
            throw new Rejection("APK 的 Android 版本要求不适用于此升级。");
        }
        if (Build.VERSION.SDK_INT >= 35
                && candidate.signingInfo.getSchemeVersion() < MIN_WHOLE_APK_SIGNING_VERSION) {
            throw new Rejection("APK 未通过完整包签名验证。");
        }
        if (!sameSigningIdentity(installed.signingInfo, candidate.signingInfo)) {
            throw new Rejection("APK 签名与已安装的指纹手机不一致。");
        }
        if (candidate.getLongVersionCode() <= installed.getLongVersionCode()) {
            throw new Rejection("候选版本必须高于现在的安装版本。");
        }
    }

    private static void verifyAdminReceiver(PackageManager packages, File apk, PackageInfo candidate)
            throws Rejection {
        ActivityInfo admin = null;
        if (candidate.receivers != null) {
            for (ActivityInfo receiver : candidate.receivers) {
                if (!LEGACY_ADMIN.equals(receiver.name)) continue;
                if (admin != null) throw adminRejected();
                admin = receiver;
            }
        }
        if (admin == null || !candidate.packageName.equals(admin.packageName)
                || !candidate.applicationInfo.enabled || !admin.enabled || !admin.exported
                || !Manifest.permission.BIND_DEVICE_ADMIN.equals(admin.permission)
                || admin.metaData == null) {
            throw adminRejected();
        }
        int metadata = admin.metaData.getInt(DeviceAdminReceiver.DEVICE_ADMIN_META_DATA, 0);
        if (metadata == 0) throw adminRejected();

        // Resolve the archived receiver's XML from the exact staged APK, not the installed app.
        ApplicationInfo archive = new ApplicationInfo(candidate.applicationInfo);
        archive.sourceDir = apk.getAbsolutePath();
        archive.publicSourceDir = archive.sourceDir;
        try (XmlResourceParser xml = packages.getResourcesForApplication(archive).getXml(metadata)) {
            int event;
            do {
                event = xml.next();
            } while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT);
            if (event != XmlPullParser.START_TAG || !"device-admin".equals(xml.getName())) {
                throw adminRejected();
            }
        } catch (PackageManager.NameNotFoundException | XmlPullParserException | IOException
                 | RuntimeException unreadable) {
            throw adminRejected();
        }
    }

    private static Rejection adminRejected() {
        return new Rejection("升级包未保留可用的原工作资料管理员组件。");
    }

    private static boolean sameSigningIdentity(SigningInfo installed, SigningInfo candidate) {
        if (installed == null || installed.hasMultipleSigners() != candidate.hasMultipleSigners()) {
            return false;
        }

        Signature[] actual = candidate.getApkContentsSigners();
        Signature[] expected = installed.getApkContentsSigners();
        if (actual == null || expected == null || expected.length == 0 || expected.length != actual.length
                || !new HashSet<>(Arrays.asList(expected)).equals(new HashSet<>(Arrays.asList(actual)))) {
            return false;
        }

        return installed.hasMultipleSigners() || Arrays.equals(
                installed.getSigningCertificateHistory(), candidate.getSigningCertificateHistory());
    }

    private static PackageInfo installedPackage(Context context, int flags)
            throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), flags);
    }

    private static String transfer(InputStream input, OutputStream output, long maxBytes)
            throws IOException, Rejection {
        MessageDigest digest = newSha256();
        byte[] buffer = new byte[BUFFER_SIZE];
        long count = 0;
        for (int length; (length = input.read(buffer)) != -1; ) {
            checkInterrupted();
            count += length;
            if (count > maxBytes) throw new Rejection("升级 APK 超过 128 MiB。");
            digest.update(buffer, 0, length);
            if (output != null) output.write(buffer, 0, length);
        }
        if (count == 0) throw new Rejection("选择的文件为空。");
        return hex(digest.digest());
    }

    private static void verifyZip(File file) throws IOException, Rejection {
        try (ZipFile archive = new ZipFile(file)) {
            if (archive.size() > MAX_ENTRIES) throw new Rejection("APK 文件条目超过上限。");
            Set<String> names = new HashSet<>();
            byte[] buffer = new byte[BUFFER_SIZE];
            long expandedBytes = 0;
            var entries = archive.entries();
            while (entries.hasMoreElements()) {
                checkInterrupted();
                ZipEntry entry = entries.nextElement();
                if (!names.add(entry.getName())) throw new Rejection("APK 有重复文件条目。");
                if (entry.isDirectory()) continue;

                long entryBytes = 0;
                CRC32 crc = new CRC32();
                try (InputStream input = archive.getInputStream(entry)) {
                    for (int length; (length = input.read(buffer)) != -1; ) {
                        checkInterrupted();
                        entryBytes += length;
                        expandedBytes += length;
                        if (expandedBytes > MAX_EXPANDED_BYTES) {
                            throw new Rejection("APK 解包检查超过大小上限。");
                        }
                        crc.update(buffer, 0, length);
                    }
                }
                if (entry.getSize() != entryBytes || entry.getCrc() != crc.getValue()) {
                    throw new Rejection("APK 文件内容校验失败。");
                }
            }

            ZipEntry manifest = archive.getEntry("AndroidManifest.xml");
            ZipEntry dex = archive.getEntry("classes.dex");
            if (manifest == null || manifest.getSize() <= 0 || dex == null || dex.getSize() <= 0) {
                throw new Rejection("请选择完整的指纹手机升级 APK。");
            }
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String hex(byte[] bytes) {
        final String digits = "0123456789abcdef";
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            output.append(digits.charAt((value & 0xff) >> 4));
            output.append(digits.charAt(value & 0xf));
        }
        return output.toString();
    }

    static File privateStageDirectory(Context context) {
        return new File(context.getCacheDir(), "verified-updates");
    }

    private static void removeExpiredFiles(File directory) {
        File[] old = directory.listFiles();
        if (old == null) return;
        long cutoff = System.currentTimeMillis() - STAGE_LIFETIME_MILLIS;
        for (File file : old) {
            if (file.lastModified() < cutoff) remove(file);
        }
    }

    static void remove(File file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException ignored) {
            // The app cache and later staging sweeps can prune unused files.
        }
    }

    record Artifact(File file, String versionName, long versionCode, String sha256) {}

    static final class Rejection extends Exception {
        Rejection(String status) {
            super(status);
        }
    }
}
