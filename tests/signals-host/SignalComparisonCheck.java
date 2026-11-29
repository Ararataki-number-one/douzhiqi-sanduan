package org.fingerprintphone.mvp;

import java.util.Locale;

public final class SignalComparisonCheck {
    private static final String ROUND = "0A1B2C3D4E5F6789";
    private static final String PERSONAL_ID = "BB3388CC665577AA";
    private static final String WORK_ID = "AA1122DD994488FF";
    private static final String OTHER_ROUND = "123456789ABCDEFF";

    public static void main(String[] args) {
        var personal = readings(SignalComparison.Side.PERSONAL, ROUND, PERSONAL_ID,
                "en-US", SignalComparison.KeyLevel.NO_KEY);
        var work = readings(SignalComparison.Side.WORK, ROUND, WORK_ID,
                "zh-CN", SignalComparison.KeyLevel.TEE);
        var result = SignalComparison.compare(work, SignalComparison.parse(personal.toText()));
        check(result.androidId() == SignalComparison.Match.DIFFERENT, "Profile-scoped IDs differ");
        check(result.systemLocales() == SignalComparison.Match.SAME, "System languages match");
        check(result.appLocales() == SignalComparison.Match.DIFFERENT, "App languages can differ");
        check(result.timeZone() == SignalComparison.Match.SAME, "System time zones match");
        check(result.hardware() == SignalComparison.Match.SAME, "Hardware can match across profiles");
        check(personal.keyLevel() == SignalComparison.KeyLevel.NO_KEY
                && SignalComparison.parse(work.toText()).keyLevel() == SignalComparison.KeyLevel.TEE,
                "Key status preserves provenance");
        check(!personal.toText().contains(PERSONAL_ID) && !work.toText().contains(WORK_ID)
                && !work.toText().contains("Asia/Shanghai") && !work.toText().contains("virtual"),
                "No raw identifiers or local strings in code");
        check(work.toText().length() == SignalComparison.MAX_CODE_LENGTH, "Canonical length");
        check(work.equals(SignalComparison.parse("\r\n" + work.toText().toLowerCase(Locale.ROOT) + "\t")),
                "Copied code parses with outer whitespace");
        check(!personal.visibleIdDigest().equals(
                readings(SignalComparison.Side.PERSONAL, OTHER_ROUND, PERSONAL_ID,
                        "en-US", SignalComparison.KeyLevel.NO_KEY).visibleIdDigest()),
                "Identifier digests change across rounds");
        check(!SignalComparison.newRound().equals(SignalComparison.newRound()), "Random rounds");
        check(SignalComparison.compare(personal,
                readings(SignalComparison.Side.WORK, ROUND, null, "en-US",
                        SignalComparison.KeyLevel.UNKNOWN)).androidId() == SignalComparison.Match.UNAVAILABLE,
                "Unavailable ID must not imply equality");

        var shortId = readings(SignalComparison.Side.WORK, ROUND, "ab", "en-US",
                SignalComparison.KeyLevel.SOFTWARE);
        var paddedId = readings(SignalComparison.Side.PERSONAL, ROUND, "00000000000000AB", "en-US",
                SignalComparison.KeyLevel.NO_KEY);
        check(SignalComparison.compare(shortId, paddedId).androidId() == SignalComparison.Match.SAME,
                "Canonical case and leading zero padding");
        reject(() -> SignalComparison.compare(personal, personal));
        reject(() -> SignalComparison.compare(work, readings(SignalComparison.Side.PERSONAL,
                OTHER_ROUND, PERSONAL_ID, "en-US", SignalComparison.KeyLevel.NO_KEY)));
        reject(() -> SignalComparison.parse(work.toText().replace("DZQ1", "DZQ2")));
        reject(() -> SignalComparison.parse(work.toText().replace(".W.", ".X.")));
        reject(() -> SignalComparison.parse(work.toText().substring(0, work.toText().length() - 1) + "Q"));
        reject(() -> SignalComparison.parse(work.toText() + ".extra"));
        reject(() -> SignalComparison.parse(work.toText() + "\0"));
        reject(() -> SignalComparison.parse(work.toText().replace("DZQ1", "ＤZQ1")));
        reject(() -> SignalComparison.parse(work.toText() + " ".repeat(9)));
        System.out.println("PASS: scoped comparison, missing signals, different-round digests, redaction, "
                + "code framing, role and version checks");
    }

    private static SignalComparison.Code readings(SignalComparison.Side side, String round, String id,
                                                  String appLocales, SignalComparison.KeyLevel key) {
        return SignalComparison.measure(side, round, id, "zh-CN,en-US",
                appLocales, "Asia/Shanghai", "synthetic virtual hardware", key);
    }

    private static void reject(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Invalid comparison was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected rejection.
        }
    }

    private static void check(boolean accepted, String description) {
        if (!accepted) throw new AssertionError(description);
    }
}
