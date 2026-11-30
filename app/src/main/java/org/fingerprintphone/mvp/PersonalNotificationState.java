package org.fingerprintphone.mvp;

/** Pure immutable status model & formatter for the personal split-VPN foreground notification. */
final class PersonalNotificationState {
    enum Phase {
        CONNECTING,
        VERIFIED,
        PAUSED,
        STOPPING
    }

    record Snapshot(Phase phase, String targetLabel, String egressIp, boolean loginAuxActive) {
        Snapshot {
            phase = phase == null ? Phase.CONNECTING : phase;
            targetLabel = targetLabel == null || targetLabel.isBlank() ? "ChatGPT" : targetLabel;
            egressIp = egressIp == null || egressIp.isBlank() ? null : egressIp.trim();
        }

        String title() {
            return switch (phase) {
                case CONNECTING -> "斗之气三段 · " + targetLabel;
                case VERIFIED -> "斗之气三段 · " + targetLabel + " 已保护";
                case PAUSED -> "斗之气三段 · " + targetLabel + " 已暂停联网";
                case STOPPING -> "斗之气三段 · 正在断开";
            };
        }

        String contentText() {
            return switch (phase) {
                case CONNECTING -> "正在连接并核验双跳出口…";
                case VERIFIED -> {
                    String base = egressIp == null ? "出口已核验 · 仅放行 " + targetLabel : "出口已核 · " + egressIp;
                    yield loginAuxActive ? base + " · 含登录分流" : base;
                }
                case PAUSED -> "线路复验未通过，点此查看或重连";
                case STOPPING -> "正在关闭个人区双跳线路…";
            };
        }

        String publicLockscreenText() {
            return switch (phase) {
                case CONNECTING -> "正在连接个人区双跳线路…";
                case VERIFIED -> "个人区双跳已保护（解锁查看出口详情）";
                case PAUSED -> "个人区线路已暂停联网";
                case STOPPING -> "正在关闭个人区双跳线路…";
            };
        }

        boolean showDisconnectAction() {
            return phase != Phase.STOPPING;
        }
    }

    private PersonalNotificationState() {}
}
