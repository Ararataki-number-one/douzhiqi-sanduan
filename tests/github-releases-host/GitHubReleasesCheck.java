package org.fingerprintphone.mvp;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.HttpsURLConnection;

public final class GitHubReleasesCheck {
    private static int passed;

    private GitHubReleasesCheck() {}

    public static void main(String[] args) throws Exception {
        equal("project-owner/repository", GitHubReleases.normalizeRepository("Project-Owner/Repository"));
        equal("owner/repo", GitHubReleases.normalizeRepository(" https://GITHUB.com/Owner/Repo.git/ "));
        equal("owner/.github", GitHubReleases.normalizeRepository("Owner/.github"));
        rejectsRepository("https://github.com.evil.example/owner/repo");
        rejectsRepository("https://someone@github.com/owner/repo");
        rejectsRepository("http://github.com/owner/repo");
        rejectsRepository("https://github.com:404/owner/repo");
        rejectsRepository("https://github.com/owner/repo?source=other");
        rejectsRepository("https://github.com/owner/repo/releases");
        rejectsRepository("owner/%2e%2e");
        rejectsRepository("owner/..");
        rejectsRepository("owner/repo\\evil");
        rejectsRepository("-owner/repo");
        rejectsRepository("owner--wrong/repo");
        rejectsRepository("x".repeat(40) + "/repo");

        String hash = "a".repeat(64);
        GitHubReleases.Release release = new GitHubReleases.Release("releases/download", "v0.5.0-dev.8+qa",
                hash, 24, true);
        URI initial = GitHubReleases.exactAssetUri(release);
        equal("https://github.com/releases/download/releases/download/v0.5.0-dev.8+qa/douzhiqi-sanduan-update.apk",
                initial.toString());
        equal("https://github.com/Releases/Download/releases/download/v0.5.0-dev.8%2Bqa/douzhiqi-sanduan-update.apk",
                GitHubReleases.redirectTarget(initial, initial,
                        "/Releases/Download/releases/download/v0.5.0-dev.8%2Bqa/douzhiqi-sanduan-update.apk").toString());
        equal("release-assets.githubusercontent.com", GitHubReleases.redirectTarget(initial, initial,
                "https://release-assets.githubusercontent.com/synthetic/object?signature=fixture").getHost());
        equal("objects.githubusercontent.com", GitHubReleases.redirectTarget(initial, initial,
                "//objects.githubusercontent.com/synthetic/object").getHost());
        rejectsIo(() -> GitHubReleases.exactAssetUri(new GitHubReleases.Release("owner/repo", "../v1", hash, 24, false)));
        rejectsIo(() -> GitHubReleases.exactAssetUri(new GitHubReleases.Release("owner/repo", "v1", hash, 0, false)));
        rejectsIo(() -> GitHubReleases.exactAssetUri(new GitHubReleases.Release("owner/repo", "v1", hash, 134_217_729, false)));
        rejectsIo(() -> GitHubReleases.exactAssetUri(new GitHubReleases.Release("owner/repo", "v1", "not-a-digest", 24, false)));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "http://release-assets.githubusercontent.com/a"));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "https://release-assets.githubusercontent.com.evil.example/a"));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "https://u@release-assets.githubusercontent.com/a"));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "https://release-assets.githubusercontent.com/a#fragment"));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "https://release-assets.githubusercontent.com/a/../b"));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "https://release-assets.githubusercontent.com/a?x=" + "a".repeat(8192)));
        rejectsIo(() -> GitHubReleases.redirectTarget(initial, initial, "https://github.com/Other/Repo/releases/download/v1/douzhiqi-sanduan-update.apk"));

        AtomicInteger disconnected = new AtomicInteger();
        byte[] payload = new byte[]{1, 2, 3};
        var exact = new GitHubReleases.ExactAssetInputStream(new ByteArrayInputStream(payload), 3,
                disconnected::incrementAndGet);
        try (exact) {
            equal(true, Arrays.equals(payload, exact.readAllBytes()));
            equal(-1, exact.read());
        }
        exact.close();
        equal(1, disconnected.get());
        try (var shortAsset = new GitHubReleases.ExactAssetInputStream(new ByteArrayInputStream(payload), 4, () -> {})) {
            rejectsIo(shortAsset::readAllBytes);
        }
        try (var extraBytes = new GitHubReleases.ExactAssetInputStream(new ByteArrayInputStream(payload), 2, () -> {})) {
            rejectsIo(extraBytes::readAllBytes);
        }
        checkPrivateDownloads(payload, hash);
        System.out.println(passed + " GitHub repository, authorization, redirect, size, and lifecycle checks passed.");
    }

    private static void checkPrivateDownloads(byte[] bytes, String hash) throws Exception {
        String sampleToken = "github_pat_" + "A".repeat(21) + "_" + "b".repeat(58);
        equal(true, GitHubReleases.isFineGrainedToken("  " + sampleToken + "\n"));
        equal(false, GitHubReleases.isFineGrainedToken("ghp_" + "A".repeat(36)));
        equal(false, GitHubReleases.isFineGrainedToken(sampleToken + "\r\nOrganization: injection"));
        equal(false, GitHubReleases.isFineGrainedToken("github_pat_" + "A".repeat(246)));
        equal(false, GitHubReleases.isFineGrainedToken(null));

        var release = new GitHubReleases.Release("owner/repo", "v0.5.0-dev.10", hash, bytes.length, true, 431);
        String api = "https://api.github.com/repos/owner/repo/releases/assets/431";
        String cdnFirst = "https://release-assets.githubusercontent.com/fixture/key?synthetic=signed";
        String cdnSecond = "https://objects.githubusercontent.com/fixture/key?synthetic=second";
        List<FakeHttps> redirectRequests = new ArrayList<>();
        GitHubReleases.ConnectionFactory redirectChain = uri -> {
            int count = redirectRequests.size();
            FakeHttps connection = switch (count) {
                case 0 -> new FakeHttps(uri, 302, cdnFirst, new byte[0]);
                case 1 -> new FakeHttps(uri, 307, cdnSecond, new byte[0]);
                case 2 -> new FakeHttps(uri, 200, null, bytes);
                default -> throw new AssertionError("Unexpected redirect hop");
            };
            redirectRequests.add(connection);
            return connection;
        };
        try (var input = GitHubReleases.openAsset(release, sampleToken, redirectChain)) {
            equal(true, Arrays.equals(bytes, input.readAllBytes()));
        }
        equal(3, redirectRequests.size());
        equal(api, redirectRequests.get(0).getURL().toString());
        equal(cdnFirst, redirectRequests.get(1).getURL().toString());
        equal(cdnSecond, redirectRequests.get(2).getURL().toString());
        equal(true, ("Bearer " + sampleToken).equals(redirectRequests.get(0).getRequestProperty("Authorization")));
        equal("application/octet-stream", redirectRequests.get(0).getRequestProperty("Accept"));
        equal("2026-03-10", redirectRequests.get(0).getRequestProperty("X-GitHub-Api-Version"));
        equal(true, redirectRequests.get(1).getRequestProperty("Authorization") == null);
        equal(true, redirectRequests.get(2).getRequestProperty("Authorization") == null);
        equal(true, redirectRequests.stream().noneMatch(FakeHttps::getInstanceFollowRedirects));
        equal(true, redirectRequests.stream().allMatch(connection -> connection.disconnected));

        AtomicInteger directRequests = new AtomicInteger();
        try (var direct = GitHubReleases.openAsset(release, sampleToken, uri -> {
            equal(api, uri.toString());
            directRequests.incrementAndGet();
            return new FakeHttps(uri, 200, null, bytes);
        })) {
            equal(true, Arrays.equals(bytes, direct.readAllBytes()));
        }
        equal(1, directRequests.get());

        rejectsPrivateRedirect(release, sampleToken, "http://release-assets.githubusercontent.com/fixture/key");
        rejectsPrivateRedirect(release, sampleToken, "https://release-assets.githubusercontent.com.example.org/fixture/key");
        rejectsPrivateRedirect(release, sampleToken, "https://api.github.com/repos/other/repo/releases/assets/42");
        rejectsPrivateRedirect(release, sampleToken, "https://github.com/owner/repo/releases/download/"
                + release.tag() + "/douzhiqi-sanduan-update.apk");
        rejectsIo(() -> GitHubReleases.openAsset(release, "invalid", GitHubReleasesCheck::unexpectedConnection));
        rejectsIo(() -> GitHubReleases.openAsset(new GitHubReleases.Release("owner/repo", "v1", hash, 3, false, 0),
                sampleToken, GitHubReleasesCheck::unexpectedConnection));
    }

    private static void rejectsPrivateRedirect(GitHubReleases.Release release, String token, String location)
            throws Exception {
        AtomicInteger count = new AtomicInteger();
        rejectsIo(() -> GitHubReleases.openAsset(release, token, uri -> {
            if (count.incrementAndGet() != 1) throw new AssertionError("Unexpected request after blocked redirect");
            return new FakeHttps(uri, 302, location, new byte[0]);
        }));
        equal(1, count.get());
    }

    private static HttpsURLConnection unexpectedConnection(URI uri) {
        throw new AssertionError("Network request accepted before validation");
    }

    private static final class FakeHttps extends HttpsURLConnection {
        private final int fixtureStatus;
        private final String location;
        private final byte[] body;
        boolean disconnected;

        FakeHttps(URI uri, int status, String location, byte[] body) throws IOException {
            super(uri.toURL());
            this.fixtureStatus = status;
            this.location = location;
            this.body = body;
        }

        @Override public int getResponseCode() { return fixtureStatus; }
        @Override public long getContentLengthLong() { return body.length; }
        @Override public String getHeaderField(String name) { return "Location".equals(name) ? location : null; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }
        @Override public String getCipherSuite() { return "fixture"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
    }

    private static void rejectsRepository(String source) {
        try {
            GitHubReleases.normalizeRepository(source);
            throw new AssertionError("Invalid repository was accepted");
        } catch (IllegalArgumentException expected) {
            passed++;
        }
    }

    private static void rejectsIo(IoAction action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Invalid release download was accepted");
        } catch (IOException expected) {
            passed++;
        }
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Unexpected result: " + actual);
        passed++;
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }
}
