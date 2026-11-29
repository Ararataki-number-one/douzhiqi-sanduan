package org.fingerprintphone.mvp;

final class LocalWebRtcProbe {
    static final String BASE_URL = "https://appassets.androidplatform.net/local-webrtc/";
    static final String RESULT_EXPRESSION = "window.__dzqRtcSummary || null";
    static final int MAX_CANDIDATES = 128;

    // This document is generated entirely by the app. Only category counts cross into Java.
    static final String HTML = """
            <!doctype html>
            <html>
            <head>
            <meta charset="utf-8">
            <meta http-equiv="Content-Security-Policy"
                  content="default-src 'none'; connect-src 'none'; base-uri 'none'; form-action 'none'; script-src 'nonce-ZHpxMy1sb2NhbC1pY2U='">
            <script nonce="ZHpxMy1sb2NhbC1pY2U=">
            (() => {
                const counts = [0, 0, 0, 0, 0];
                let total = 0;
                let connection;
                let timer;
                let done = false;

                function finish(state) {
                    if (done) return;
                    done = true;
                    clearTimeout(timer);
                    window.__dzqRtcSummary = [state, ...counts];
                    if (connection) {
                        connection.onicecandidate = null;
                        connection.onicegatheringstatechange = null;
                        try { connection.close(); } catch (_) {}
                    }
                }

                function category(candidate) {
                    const parts = (!candidate.type || !candidate.address) && typeof candidate.candidate === "string"
                        ? candidate.candidate.trim().split(" ").filter(Boolean) : [];
                    const type = candidate.type || (parts[6] === "typ" ? parts[7] : "");
                    if (type !== "host") return 4;
                    let address = (candidate.address || parts[4] || "").toLowerCase();
                    if (address.endsWith(".local") || address.endsWith(".local.")) return 0;
                    const octets = address.split(".");
                    if (octets.length === 4 && octets.every(part => /^[0-9]{1,3}$/.test(part)
                            && Number(part) <= 255)) return 1;
                    if (address.startsWith("[") && address.endsWith("]")) address = address.slice(1, -1);
                    address = address.split("%")[0];
                    return address.includes(":") && /^[0-9a-f:.]+$/.test(address) ? 2 : 3;
                }

                if (!window.isSecureContext || typeof window.RTCPeerConnection !== "function") {
                    finish("unavailable");
                    return;
                }
                try {
                    connection = new window.RTCPeerConnection({iceServers: []});
                    connection.onicecandidate = event => {
                        const candidate = event.candidate;
                        if (done) return;
                        if (candidate === null) {
                            finish("complete");
                        } else if (candidate && candidate.candidate) {
                            counts[category(candidate)]++;
                            if (++total >= 128) finish("limit");
                        }
                    };
                    connection.onicegatheringstatechange = () => {
                        if (connection.iceGatheringState === "complete") finish("complete");
                    };
                    timer = setTimeout(() => finish("timeout"), 3600);
                    connection.createDataChannel("local-check");
                    connection.createOffer()
                        .then(offer => { if (!done) return connection.setLocalDescription(offer); })
                        .catch(() => finish("error"));
                } catch (_) {
                    finish("error");
                }
            })();
            </script>
            </head>
            <body></body>
            </html>
            """;

    private LocalWebRtcProbe() {}
}
