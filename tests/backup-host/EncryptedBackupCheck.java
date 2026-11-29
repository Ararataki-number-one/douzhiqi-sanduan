package org.fingerprintphone.mvp;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class EncryptedBackupCheck {
    private static final byte[] FIXTURE = ("{\"version\":1,\"environment\":{\"name\":\"合成环境\"},"
            + "\"route\":{\"credential\":\"test-backup-credential-only\"}}").getBytes(StandardCharsets.UTF_8);
    private static final char[] PASSWORD = "演练 use-only fixture".toCharArray();

    public static void main(String[] args) throws Exception {
        verifyDocumentScope();
        byte[] encrypted = EncryptedBackup.encrypt(FIXTURE, PASSWORD);
        check(Arrays.equals(FIXTURE, decrypt(encrypted, PASSWORD)), "Unicode and route data round-trip");
        check(!new String(encrypted, StandardCharsets.ISO_8859_1).contains("test-backup-credential-only"),
                "The synthetic credential is absent from the envelope");

        byte[] nextExport = EncryptedBackup.encrypt(FIXTURE, PASSWORD);
        check(!Arrays.equals(Arrays.copyOfRange(encrypted, 24, 52),
                Arrays.copyOfRange(nextExport, 24, 52)), "Fresh salt and nonce");

        rejects(EncryptedBackup.Problem.AUTHENTICATION, encrypted, "a different passphrase".toCharArray());
        byte[] changedCiphertext = encrypted.clone();
        changedCiphertext[changedCiphertext.length - 1] ^= 1;
        rejects(EncryptedBackup.Problem.AUTHENTICATION, changedCiphertext, PASSWORD);
        byte[] changedNonce = encrypted.clone();
        changedNonce[51] ^= 1;
        rejects(EncryptedBackup.Problem.AUTHENTICATION, changedNonce, PASSWORD);

        byte[] unknownVersion = encrypted.clone();
        unknownVersion[4]++;
        rejects(EncryptedBackup.Problem.FORMAT, unknownVersion, PASSWORD);
        byte[] excessiveMemory = encrypted.clone();
        ByteBuffer.wrap(excessiveMemory).putInt(8, Integer.MAX_VALUE);
        rejects(EncryptedBackup.Problem.FORMAT, excessiveMemory, PASSWORD);
        byte[] excessiveCiphertext = encrypted.clone();
        ByteBuffer.wrap(excessiveCiphertext).putInt(20, Integer.MAX_VALUE);
        rejects(EncryptedBackup.Problem.FORMAT, excessiveCiphertext, PASSWORD);
        rejects(EncryptedBackup.Problem.FORMAT, Arrays.copyOf(encrypted, encrypted.length - 1), PASSWORD);
        rejects(EncryptedBackup.Problem.FORMAT, Arrays.copyOf(encrypted, encrypted.length + 1), PASSWORD);
        rejects(EncryptedBackup.Problem.PASSWORD, encrypted, " ".repeat(15).toCharArray());
        try {
            EncryptedBackup.encrypt(new byte[128 * 1024 + 1], PASSWORD);
            throw new AssertionError("Oversized export was accepted");
        } catch (EncryptedBackup.Failure rejected) {
            check(rejected.problem == EncryptedBackup.Problem.FORMAT, "Oversized exports are rejected");
        }
        System.out.println("PASS: round-trip, nonce/salt uniqueness, credential confidentiality, wrong password, "
                + "tampering, version and KDF/payload bounds, truncation, trailing bytes, password policy, "
                + "and current-profile document scope");
    }

    private static void verifyDocumentScope() {
        check(BackupDocumentScope.isCurrentUser(null, id -> false), "Unqualified URI uses the caller's profile");
        check(BackupDocumentScope.isCurrentUser("10", id -> id == 10), "An explicit current user is allowed");
        for (String invalid : new String[]{"", "0", "11", "-1", "+10", "%31%30", "١٠",
                "10@20", "2147483648", "01234567890"}) {
            check(!BackupDocumentScope.isCurrentUser(invalid, id -> id == 10),
                    "Other-user or malformed URI prefix is rejected: " + invalid);
        }
    }

    private static byte[] decrypt(byte[] envelope, char[] password) throws Exception {
        return EncryptedBackup.decrypt(new ByteArrayInputStream(envelope), password);
    }

    private static void rejects(EncryptedBackup.Problem expected, byte[] envelope, char[] password)
            throws Exception {
        try {
            decrypt(envelope, password);
            throw new AssertionError("Expected backup rejection: " + expected);
        } catch (EncryptedBackup.Failure rejected) {
            check(rejected.problem == expected, "Unexpected rejection: " + rejected.problem);
        }
    }

    private static void check(boolean verified, String reason) {
        if (!verified) throw new AssertionError(reason);
    }
}
