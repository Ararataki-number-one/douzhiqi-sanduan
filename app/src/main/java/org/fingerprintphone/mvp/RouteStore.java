package org.fingerprintphone.mvp;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;

final class RouteStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "org.fingerprintphone.mvp.route.v1";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final byte FORMAT_VERSION = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    // The bounded 2 MiB UTF-8 subscription can expand when its allowlisted fields become JSON.
    private static final int MAX_PLAINTEXT_BYTES = 12 * 1024 * 1024;
    private static final int MIN_RECORD_BYTES = 1 + IV_BYTES + TAG_BITS / 8;

    private final AtomicFile file;

    RouteStore(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "route.v1"));
    }

    boolean exists() {
        File base = file.getBaseFile();
        // AtomicFile.openRead() can recover a committed legacy backup. A .new
        // file by itself may be an interrupted write and is not a saved route.
        return base.isFile() || new File(base.getPath() + ".bak").isFile();
    }

    /** Called after controller synchronization has withdrawn forwarding and persisted revalidation. */
    void eraseLocalConfiguration() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) {
            store.deleteEntry(KEY_ALIAS);
            if (store.containsAlias(KEY_ALIAS)) throw new IOException("Route key still exists");
        }

        // Retire the key first, so any file left by a failed filesystem deletion is unreadable.
        file.delete();
        File base = file.getBaseFile();
        if (base.exists() || new File(base.getPath() + ".new").exists()
                || new File(base.getPath() + ".bak").exists()) {
            throw new IOException("Encrypted route file still exists");
        }
    }

    @SuppressWarnings("deprecation")
    static SignalComparison.KeyLevel keySecurity() {
        try {
            SecretKey key = getKey(false);
            if (key == null) return SignalComparison.KeyLevel.NO_KEY;
            SecretKeyFactory factory = SecretKeyFactory.getInstance(key.getAlgorithm(), KEYSTORE);
            KeyInfo info = (KeyInfo) factory.getKeySpec(key, KeyInfo.class);
            if (Build.VERSION.SDK_INT < 31) {
                return info.isInsideSecureHardware() ? SignalComparison.KeyLevel.HARDWARE
                        : SignalComparison.KeyLevel.SOFTWARE;
            }
            return switch (info.getSecurityLevel()) {
                case KeyProperties.SECURITY_LEVEL_SOFTWARE -> SignalComparison.KeyLevel.SOFTWARE;
                case KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> SignalComparison.KeyLevel.TEE;
                case KeyProperties.SECURITY_LEVEL_STRONGBOX -> SignalComparison.KeyLevel.STRONGBOX;
                case KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> SignalComparison.KeyLevel.HARDWARE;
                default -> SignalComparison.KeyLevel.UNKNOWN;
            };
        } catch (Exception unavailable) {
            return SignalComparison.KeyLevel.UNKNOWN;
        }
    }

    RouteConfiguration load() throws Exception {
        byte[] encrypted = readSavedRecord();
        return encrypted == null ? null : decode(encrypted);
    }

    Snapshot snapshot() throws Exception {
        byte[] encrypted = readSavedRecord();
        if (encrypted == null) return new Snapshot(null, null);
        return new Snapshot(decode(encrypted), MessageDigest.getInstance("SHA-256").digest(encrypted));
    }

    private byte[] readSavedRecord() throws IOException {
        try {
            return readRecord();
        } catch (FileNotFoundException missing) {
            if (exists()) {
                throw missing;
            }
            return null;
        }
    }

    private static RouteConfiguration decode(byte[] encrypted) throws Exception {
        int header = 1 + IV_BYTES;
        if (encrypted[0] != FORMAT_VERSION) {
            throw new IOException("Encrypted route format");
        }
        Cipher cipher = Cipher.getInstance(CIPHER);
        GCMParameterSpec parameters = new GCMParameterSpec(TAG_BITS, encrypted, 1, IV_BYTES);
        SecretKey key = getKey(false);
        if (key == null) throw new IOException("Encrypted route key is unavailable");
        cipher.init(Cipher.DECRYPT_MODE, key, parameters);
        cipher.updateAAD(new byte[]{FORMAT_VERSION});
        byte[] plaintext = cipher.doFinal(encrypted, header, encrypted.length - header);
        try {
            return RouteConfiguration.fromStoredJson(new String(plaintext, StandardCharsets.UTF_8));
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    record Snapshot(RouteConfiguration route, byte[] ciphertextDigest) { }

    void save(RouteConfiguration route) throws Exception {
        byte[] plaintext = route.toStoredJson().toString().getBytes(StandardCharsets.UTF_8);
        byte[] iv;
        byte[] encrypted;
        try {
            if (plaintext.length > MAX_PLAINTEXT_BYTES) throw new IOException("Route is too large to save");
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, getKey(true));
            cipher.updateAAD(new byte[]{FORMAT_VERSION});
            iv = cipher.getIV();
            if (iv.length != IV_BYTES) throw new IOException("Encrypted route IV");
            encrypted = cipher.doFinal(plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }

        byte[] record = ByteBuffer.allocate(1 + iv.length + encrypted.length)
                .put(FORMAT_VERSION)
                .put(iv)
                .put(encrypted)
                .array();
        FileOutputStream output = file.startWrite();
        try {
            output.write(record);
            file.finishWrite(output);
        } catch (IOException failed) {
            file.failWrite(output);
            throw failed;
        }
        if (!Arrays.equals(record, readRecord())) {
            throw new IOException("Encrypted route write did not persist");
        }
    }

    private byte[] readRecord() throws IOException {
        try (FileInputStream input = file.openRead()) {
            long size = input.getChannel().size();
            if (size < MIN_RECORD_BYTES || size > MIN_RECORD_BYTES + MAX_PLAINTEXT_BYTES) {
                throw new IOException("Encrypted route size");
            }
            byte[] record = new byte[(int) size];
            new DataInputStream(input).readFully(record);
            if (input.read() != -1) throw new IOException("Encrypted route changed during read");
            return record;
        }
    }

    private static SecretKey getKey(boolean create) throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        if (existing != null || !create) {
            return existing;
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
