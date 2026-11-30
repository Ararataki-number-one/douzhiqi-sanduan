package org.fingerprintphone.mvp;

public final class PersonalNotificationStateCheck {
    private PersonalNotificationStateCheck() {}

    public static void main(String[] args) {
        var connecting = new PersonalNotificationState.Snapshot(
                PersonalNotificationState.Phase.CONNECTING, "ChatGPT", null, false);
        requireEqual("斗之气三段 · ChatGPT", connecting.title());
        requireEqual("正在连接并核验双跳出口…", connecting.contentText());
        requireEqual(true, connecting.showDisconnectAction());

        var verified = new PersonalNotificationState.Snapshot(
                PersonalNotificationState.Phase.VERIFIED, "ChatGPT", "203.0.113.42", false);
        requireEqual("斗之气三段 · ChatGPT 已保护", verified.title());
        requireEqual("出口已核 · 203.0.113.42", verified.contentText());
        requireEqual("个人区双跳已保护（解锁查看出口详情）", verified.publicLockscreenText());
        requireEqual(false, verified.publicLockscreenText().contains("203.0.113.42"));
        requireEqual(true, verified.showDisconnectAction());

        var verifiedGeminiAux = new PersonalNotificationState.Snapshot(
                PersonalNotificationState.Phase.VERIFIED, "Gemini", "198.51.100.7", true);
        requireEqual("斗之气三段 · Gemini 已保护", verifiedGeminiAux.title());
        requireEqual("出口已核 · 198.51.100.7 · 含登录分流", verifiedGeminiAux.contentText());

        var paused = new PersonalNotificationState.Snapshot(
                PersonalNotificationState.Phase.PAUSED, "Gemini", null, false);
        requireEqual("斗之气三段 · Gemini 已暂停联网", paused.title());
        requireEqual("线路复验未通过，点此查看或重连", paused.contentText());
        requireEqual(true, paused.showDisconnectAction());

        var stopping = new PersonalNotificationState.Snapshot(
                PersonalNotificationState.Phase.STOPPING, "ChatGPT", null, false);
        requireEqual("斗之气三段 · 正在断开", stopping.title());
        requireEqual(false, stopping.showDisconnectAction());

        var dup = new PersonalNotificationState.Snapshot(
                PersonalNotificationState.Phase.VERIFIED, "ChatGPT", " 203.0.113.42 ", false);
        requireEqual(verified, dup);

        System.out.println("PASS: PersonalNotificationState formatting, privacy lockscreen copy, deduplication, and stop-button gating.");
    }

    private static void requireEqual(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected <" + expected + "> but got <" + actual + ">");
        }
    }
}
