package org.fingerprintphone.mvp;

import java.io.EOFException;
import java.io.IOException;
import java.net.ProtocolException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.util.IdentityHashMap;
import java.util.Locale;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLProtocolException;

/** Fixed, shareable categories for an HTTPS probe. Raw exception data never leaves this classifier. */
enum ProbeIssue {
    DNS("DNS 查询失败", "请确认设备已联网，再核对入口节点后重新检测。"),
    TIMEOUT("探针超时", "请确认设备已联网后重试。若连续超时，可重新读取订阅，换一个入口再核验。"),
    TLS_CERTIFICATE("TLS 证书校验失败", "请核对设备日期和时间。时间正确仍失败时，可换一个入口再核验。"),
    TLS_HOSTNAME("TLS 证书的主机名不匹配", "请重新读取原入口订阅并核对节点，或换一个入口后重新核验。"),
    TLS_PINNING("TLS 证书钉扎校验失败", "请重新读取原入口订阅并核对节点，或换一个入口后重新核验。"),
    TLS_PEER_CERT_MISSING("TLS 对端未提供证书", retryEntry()),
    TLS_PEER_IDENTITY("TLS 对端身份未通过验证", "请核对设备时间和已选入口节点，再重新检测。"),
    TLS_HANDSHAKE_EARLY_CLOSE("TLS 握手期间连接提前关闭", retryEntry()),
    TLS_EARLY_CLOSE("TLS 连接提前关闭", retryEntry()),
    TLS_PROTOCOL("TLS 协议失败", retryEntry()),
    TLS_OTHER("TLS 读取或握手失败", "请核对设备时间后重新检测。若仍失败，可重新读取订阅，换一个入口再核验。"),
    TRANSPORT("探针传输失败", retryEntry()),
    HTTP_RESPONSE("HTTPS 响应状态异常", retryEntry()),
    INVALID_RESPONSE("HTTPS 响应格式异常", retryEntry()),
    EXIT_MISMATCH("探针观察到的公网地址与预期出口 IP 不一致", "请核对配置的出口 IP，再重新核验。");

    private static final int CAUSE_LIMIT = 8;
    private static final int MESSAGE_LIMIT = 512;
    private final String label;
    private final String guidance;

    ProbeIssue(String label, String guidance) {
        this.label = label;
        this.guidance = guidance;
    }

    String label() { return label; }

    boolean canRetryEntryAddress() {
        return this == DNS || this == TIMEOUT || this == TRANSPORT
                || this == TLS_HANDSHAKE_EARLY_CLOSE || this == TLS_EARLY_CLOSE;
    }

    String guidance() { return guidance; }

    static boolean canUseBackup(boolean clash, boolean ipv4, IOException failure) {
        return clash && ipv4 && !(failure instanceof ProtocolException);
    }

    static ProbeIssue classify(IOException failure) {
        boolean tls = false;
        boolean handshake = false;
        boolean peerIdentity = false;
        boolean protocol = false;
        boolean certificate = false;
        boolean certMissing = false;
        boolean pinnedCert = false;
        boolean hostname = false;
        boolean earlyClose = false;
        boolean timeout = false;
        boolean dns = false;
        var seen = new IdentityHashMap<Throwable, Boolean>();
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < CAUSE_LIMIT && seen.put(cause, true) == null; depth++) {
            boolean isTls = cause instanceof SSLException;
            boolean isCertificate = cause instanceof CertificateException || cause instanceof CertPathValidatorException
                    || cause instanceof CertPathBuilderException;
            tls |= isTls;
            handshake |= cause instanceof SSLHandshakeException;
            protocol |= cause instanceof SSLProtocolException;
            peerIdentity |= cause instanceof SSLPeerUnverifiedException;
            certificate |= isCertificate;
            dns |= cause instanceof UnknownHostException;
            timeout |= cause instanceof SocketTimeoutException;
            earlyClose |= cause instanceof EOFException;
            if (isTls || isCertificate || cause instanceof SocketException) {
                String marker = messagePrefix(cause.getMessage());
                if (isTls || isCertificate) {
                    hostname |= isHostnameMismatch(marker);
                    pinnedCert |= marker.contains("certificate pinning failure");
                    certMissing |= marker.contains("no peer certificate") || marker.contains("peer did not return a certificate");
                    certificate |= marker.contains("certificate_verify_failed") || marker.contains("trust anchor for certification path not found");
                }
                earlyClose |= marker.contains("unexpected eof") || marker.contains("unexpected_eof")
                        || marker.contains("closed by peer")
                        || marker.contains("connection reset") || marker.contains("broken pipe")
                        || marker.contains("remote host terminated the handshake")
                        || marker.contains("peer shut down incorrectly") || marker.contains("connection closed during handshake");
                handshake |= isTls && marker.contains("handshake");
            }
            cause = cause.getCause();
        }
        if (hostname) return TLS_HOSTNAME;
        if (pinnedCert) return TLS_PINNING;
        if (certMissing) return TLS_PEER_CERT_MISSING;
        if (certificate) return TLS_CERTIFICATE;
        if (peerIdentity) return TLS_PEER_IDENTITY;
        if (dns) return DNS;
        if (timeout) return TIMEOUT;
        if (tls && earlyClose) return handshake ? TLS_HANDSHAKE_EARLY_CLOSE : TLS_EARLY_CLOSE;
        if (protocol) return TLS_PROTOCOL;
        if (tls) return TLS_OTHER;
        return failure instanceof ProtocolException ? INVALID_RESPONSE : TRANSPORT;
    }

    private static String messagePrefix(String message) {
        return message == null ? "" : message.substring(0, Math.min(message.length(), MESSAGE_LIMIT)).toLowerCase(Locale.ROOT);
    }

    private static boolean isHostnameMismatch(String marker) {
        return (marker.contains("hostname ") && marker.contains(" not verified"))
                || marker.contains("hostname mismatch") || marker.contains("no subject alternative dns name matching")
                || marker.contains("no subject alternative names matching")
                || (marker.contains("no name matching ") && marker.contains(" found"));
    }

    static String describeFailure(ProbeIssue primary, ProbeIssue backup) {
        String first = "首选探针：" + primary.label() + "。";
        if (backup == null) return first + primary.guidance();
        return first + "备用探针：" + backup.label() + "。" + (primary.guidance().equals(backup.guidance()) ? backup.guidance()
                : "首选处理：" + primary.guidance() + "备用处理：" + backup.guidance());
    }

    private static String retryEntry() {
        return "请重新检测。若仍失败，可重新读取订阅，换一个入口再核验。";
    }
}
