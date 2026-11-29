package org.fingerprintphone.mvp;

import java.net.InetAddress;

/** A local, point-in-time measurement. Live VPN status is reported separately by the controller. */
record PersonalNetworkEvidence(long checkedAtMillis, Check vpn, Check dns, Check https, int httpStatus,
                               long dnsMillis, long httpsMillis, InetAddress observedEgress, InetAddress expectedEgress,
                               Boolean expectedMatch, boolean endToEndVerified, boolean leasePublished, Stage failureStage,
                               VpnController.ProbeEndpoint endpoint, ProbeIssue primaryIssue, ProbeIssue fallbackIssue,
                               boolean fallbackAttempted) {
    enum Check { PASSED, FAILED, NOT_TESTED, NOT_REQUIRED }
    enum Stage { PRECHECK, VPN, DNS, HTTPS, EXIT, TRAFFIC, REVIEW, RELEASE, NETWORK_CHANGED }
    enum Hop { NOT_INDEPENDENTLY_TESTED }

    Hop entryHop() { return Hop.NOT_INDEPENDENTLY_TESTED; }
    Hop exitHop() { return Hop.NOT_INDEPENDENTLY_TESTED; }

    /** Raw addresses are available for the local UI only, even when an object is logged by mistake. */
    @Override public String toString() {
        return "PersonalNetworkEvidence[" + vpn + ", " + dns + ", " + https + ", " + failureStage
                + ", endToEnd=" + endToEndVerified + ", lease=" + leasePublished + "]";
    }
}
