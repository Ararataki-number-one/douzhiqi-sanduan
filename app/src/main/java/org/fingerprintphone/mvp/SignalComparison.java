package org.fingerprintphone.mvp;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class SignalComparison {
    private static final String PREFIX = "DZQ1";
    private static final String UNAVAILABLE = "X";
    private static final int DIGEST_BYTES = 8;
    static final int MAX_CODE_LENGTH = 110;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final Pattern HASH = Pattern.compile("[0-9A-F]{16}");
    private static final Pattern ANDROID_ID = Pattern.compile("[0-9A-Fa-f]{1,16}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private SignalComparison() {}

    static String newRound() {
        byte[] random = new byte[DIGEST_BYTES];
        RANDOM.nextBytes(random);
        return hex(random);
    }

    static Code measure(Side side, String round, String androidId, String systemLocales,
                        String appLocales, String timeZone, String hardware, KeyLevel keyLevel) {
        if (!HASH.matcher(round).matches()) throw new IllegalArgumentException("Invalid comparison round");
        String canonicalId = androidId != null && ANDROID_ID.matcher(androidId).matches()
                ? "0000000000000000".substring(androidId.length()) + androidId.toUpperCase(Locale.ROOT)
                : null;
        return new Code(side, round,
                digest(round, "android-id", canonicalId),
                digest(round, "system-locales", systemLocales),
                digest(round, "app-locales", appLocales),
                digest(round, "time-zone", timeZone),
                digest(round, "hardware", hardware),
                keyLevel);
    }

    static Code parse(String input) {
        if (input == null || input.length() > MAX_CODE_LENGTH + 8) throw invalidCode();
        for (int index = 0; index < input.length(); index++) {
            char character = input.charAt(index);
            if (character > 126 || (character < 32 && character != '\t'
                    && character != '\r' && character != '\n')) throw invalidCode();
        }
        String[] parts = input.trim().toUpperCase(Locale.ROOT).split("\\.", -1);
        if (parts.length != 9 || !PREFIX.equals(parts[0]) || !HASH.matcher(parts[2]).matches()) {
            throw invalidCode();
        }
        for (int index = 3; index <= 7; index++) {
            if (!UNAVAILABLE.equals(parts[index]) && !HASH.matcher(parts[index]).matches()) {
                throw invalidCode();
            }
        }
        Side side = switch (parts[1]) {
            case "P" -> Side.PERSONAL;
            case "W" -> Side.WORK;
            default -> throw invalidCode();
        };
        KeyLevel level = KeyLevel.parse(parts[8]);
        return new Code(side, parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], level);
    }

    static Comparison compare(Code local, Code peer) {
        if (local.side() == peer.side() || !local.round().equals(peer.round())) {
            throw new IllegalArgumentException("Comparison requires opposite sides of one round");
        }
        return new Comparison(compareDigest(local.androidIdDigest(), peer.androidIdDigest()),
                compareDigest(local.systemLocalesDigest(), peer.systemLocalesDigest()),
                compareDigest(local.appLocalesDigest(), peer.appLocalesDigest()),
                compareDigest(local.timeZoneDigest(), peer.timeZoneDigest()),
                compareDigest(local.hardwareDigest(), peer.hardwareDigest()));
    }

    private static Match compareDigest(String first, String second) {
        if (UNAVAILABLE.equals(first) || UNAVAILABLE.equals(second)) return Match.UNAVAILABLE;
        return first.equals(second) ? Match.SAME : Match.DIFFERENT;
    }

    private static String digest(String round, String field, String value) {
        if (value == null || value.isEmpty()) return UNAVAILABLE;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(round.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
            mac.update(("dzq3/signals/v1/" + field + "\0").getBytes(StandardCharsets.US_ASCII));
            return hex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8))).substring(0, DIGEST_BYTES * 2);
        } catch (GeneralSecurityException unavailable) {
            return UNAVAILABLE;
        }
    }

    private static String hex(byte[] data) {
        char[] text = new char[data.length * 2];
        for (int index = 0; index < data.length; index++) {
            text[2 * index] = HEX[(data[index] & 255) >>> 4];
            text[2 * index + 1] = HEX[data[index] & 15];
        }
        return new String(text);
    }

    private static IllegalArgumentException invalidCode() {
        return new IllegalArgumentException("Invalid signal comparison code");
    }

    enum Side { PERSONAL, WORK }

    enum Match { SAME, DIFFERENT, UNAVAILABLE }

    enum KeyLevel {
        NO_KEY("N"), SOFTWARE("S"), TEE("T"), STRONGBOX("B"), HARDWARE("H"), UNKNOWN("U");

        private final String wireCode;

        KeyLevel(String wireCode) {
            this.wireCode = wireCode;
        }

        private static KeyLevel parse(String wireCode) {
            for (KeyLevel level : values()) {
                if (level.wireCode.equals(wireCode)) return level;
            }
            throw invalidCode();
        }
    }

    record Code(Side side, String round, String androidIdDigest, String systemLocalesDigest,
                String appLocalesDigest, String timeZoneDigest, String hardwareDigest, KeyLevel keyLevel) {
        String toText() {
            return String.join(".", PREFIX, side == Side.PERSONAL ? "P" : "W", round, androidIdDigest,
                    systemLocalesDigest, appLocalesDigest, timeZoneDigest, hardwareDigest, keyLevel.wireCode);
        }

        String visibleIdDigest() {
            return UNAVAILABLE.equals(androidIdDigest) ? null : androidIdDigest;
        }
    }

    record Comparison(Match androidId, Match systemLocales, Match appLocales, Match timeZone,
                      Match hardware) {}
}
