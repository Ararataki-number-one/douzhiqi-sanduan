package org.fingerprintphone.mvp;

import org.bouncycastle.crypto.PasswordConverter;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class EncryptedBackup {
    static final int MIN_PASSWORD_CHARACTERS = 12;
    static final int MAX_PASSWORD_CHARACTERS = 256;
    private static final int MAX_PLAINTEXT_BYTES = 128 * 1024;
    private static final byte[] MAGIC = {'D', 'Z', 'Q', '3'};
    private static final byte FORMAT_VERSION = 1;
    private static final byte ARGON2ID = 1;
    private static final byte AES_256_GCM = 1;
    private static final int MEMORY_KIB = 65_536;
    private static final int ITERATIONS = 3;
    private static final int LANES = 4;
    private static final int SALT_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    private static final int KEY_BYTES = 32;
    private static final int TAG_BYTES = 16;
    private static final int HEADER_BYTES = MAGIC.length + 4 + 4 * Integer.BYTES
            + SALT_BYTES + NONCE_BYTES;
    private static final SecureRandom RANDOM = new SecureRandom();

    private EncryptedBackup() {}

    static boolean validPassword(char[] password) {
        if (password == null || password.length > 2 * MAX_PASSWORD_CHARACTERS) return false;
        int characters = Character.codePointCount(password, 0, password.length);
        if (characters < MIN_PASSWORD_CHARACTERS || characters > MAX_PASSWORD_CHARACTERS) return false;
        for (char character : password) {
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) return true;
        }
        return false;
    }

    static byte[] encrypt(byte[] plaintext, char[] password) throws Failure {
        requirePassword(password);
        if (plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new Failure(Problem.FORMAT);
        }
        byte[] salt = new byte[SALT_BYTES];
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(nonce);
        int ciphertextBytes = plaintext.length + TAG_BYTES;
        byte[] header = ByteBuffer.allocate(HEADER_BYTES)
                .put(MAGIC)
                .put(FORMAT_VERSION).put(ARGON2ID).put(AES_256_GCM).put((byte) 0)
                .putInt(MEMORY_KIB).putInt(ITERATIONS).putInt(LANES).putInt(ciphertextBytes)
                .put(salt).put(nonce).array();
        byte[] key = deriveKey(password, salt);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, key, nonce, header);
            byte[] ciphertext = cipher.doFinal(plaintext);
            byte[] backup = Arrays.copyOf(header, header.length + ciphertext.length);
            System.arraycopy(ciphertext, 0, backup, header.length, ciphertext.length);
            return backup;
        } catch (GeneralSecurityException unavailable) {
            throw new Failure(Problem.CRYPTO);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    static byte[] decrypt(InputStream source, char[] password) throws IOException, Failure {
        requirePassword(password);
        DataInputStream input = new DataInputStream(source);
        byte[] header = new byte[HEADER_BYTES];
        byte[] salt = new byte[SALT_BYTES];
        byte[] nonce = new byte[NONCE_BYTES];
        byte[] ciphertext;
        try {
            input.readFully(header);
            ByteBuffer fields = ByteBuffer.wrap(header);
            byte[] magic = new byte[MAGIC.length];
            fields.get(magic);
            if (!Arrays.equals(MAGIC, magic) || fields.get() != FORMAT_VERSION
                    || fields.get() != ARGON2ID || fields.get() != AES_256_GCM || fields.get() != 0
                    || fields.getInt() != MEMORY_KIB || fields.getInt() != ITERATIONS
                    || fields.getInt() != LANES) {
                throw new Failure(Problem.FORMAT);
            }
            int ciphertextBytes = fields.getInt();
            if (ciphertextBytes <= TAG_BYTES || ciphertextBytes > MAX_PLAINTEXT_BYTES + TAG_BYTES) {
                throw new Failure(Problem.FORMAT);
            }
            fields.get(salt).get(nonce);
            ciphertext = new byte[ciphertextBytes];
            input.readFully(ciphertext);
            if (input.read() != -1) throw new Failure(Problem.FORMAT);
        } catch (EOFException truncated) {
            throw new Failure(Problem.FORMAT);
        }
        byte[] key = deriveKey(password, salt);
        try {
            return cipher(Cipher.DECRYPT_MODE, key, nonce, header).doFinal(ciphertext);
        } catch (BadPaddingException unauthenticated) {
            throw new Failure(Problem.AUTHENTICATION);
        } catch (GeneralSecurityException unavailable) {
            throw new Failure(Problem.CRYPTO);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce, byte[] header)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(8 * TAG_BYTES, nonce));
        cipher.updateAAD(header);
        return cipher;
    }

    private static void requirePassword(char[] password) throws Failure {
        if (!validPassword(password)) throw new Failure(Problem.PASSWORD);
    }

    // RFC 9106's 64 MiB Argon2id profile, with one allocation at a time on this device.
    private static synchronized byte[] deriveKey(char[] password, byte[] salt) throws Failure {
        byte[] encodedPassword = null;
        byte[] key = new byte[KEY_BYTES];
        Argon2Parameters parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(MEMORY_KIB).withIterations(ITERATIONS).withParallelism(LANES)
                .withSalt(salt).build();
        try {
            encodedPassword = PasswordConverter.UTF8.convert(password);
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(parameters);
            generator.generateBytes(encodedPassword, key);
            return key;
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            Arrays.fill(key, (byte) 0);
            throw new Failure(Problem.CRYPTO);
        } finally {
            parameters.clear();
            if (encodedPassword != null) Arrays.fill(encodedPassword, (byte) 0);
        }
    }

    enum Problem { PASSWORD, FORMAT, AUTHENTICATION, CRYPTO }

    static final class Failure extends Exception {
        final Problem problem;

        Failure(Problem problem) {
            this.problem = problem;
        }
    }
}
