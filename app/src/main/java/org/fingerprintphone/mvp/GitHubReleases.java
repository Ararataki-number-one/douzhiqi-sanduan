package org.fingerprintphone.mvp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** Public and one-time authenticated GitHub releases. Invoke requests on a worker thread. */
final class GitHubReleases {
    static final String APK_ASSET_NAME = "douzhiqi-sanduan-update.apk";
    private static final String API_VERSION = "2026-03-10";
    private static final int RELEASES_PER_PAGE = 16;
    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    private static final long MAX_ASSET_BYTES = 128L * 1024 * 1024;
    private static final int MAX_REDIRECTS = 4;
    private static final int MAX_REDIRECT_LENGTH = 8192;
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int READ_TIMEOUT_MILLIS = 20_000;
    private static final long METADATA_TIMEOUT_NANOS = 30_000_000_000L;
    private static final Set<String> ASSET_HOSTS = Set.of("release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com");
    private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?");
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern TAG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,127}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FINE_GRAINED_TOKEN = Pattern.compile("github_pat_[A-Za-z0-9_]{20,245}");

    private GitHubReleases() {}

    static String normalizeRepository(String userInput) {
        String value = userInput == null ? "" : userInput.trim();
        if (value.length() > 192) throw invalidRepository();
        if (value.regionMatches(true, 0, "https://", 0, 8)) {
            URI uri;
            try {
                uri = URI.create(value);
            } catch (IllegalArgumentException invalid) {
                throw invalidRepository();
            }
            if (!isHttps(uri) || !"github.com".equalsIgnoreCase(uri.getHost())
                    || uri.getRawQuery() != null || uri.getRawPath() == null || !uri.getRawPath().startsWith("/")) {
                throw invalidRepository();
            }
            value = uri.getRawPath().substring(1);
            if (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        }
        String[] segments = value.split("/", -1);
        if (segments.length != 2 || !OWNER.matcher(segments[0]).matches() || segments[0].contains("--")) {
            throw invalidRepository();
        }
        String name = segments[1];
        if (name.toLowerCase(Locale.ROOT).endsWith(".git")) name = name.substring(0, name.length() - 4);
        if (!REPOSITORY.matcher(name).matches() || ".".equals(name) || "..".equals(name)
                || name.toLowerCase(Locale.ROOT).endsWith(".git")) {
            throw invalidRepository();
        }
        return (segments[0] + "/" + name).toLowerCase(Locale.ROOT);
    }

    static Release fetch(String repository) throws IOException {
        return fetchRelease(repository, null);
    }

    static Release fetch(String repository, String token) throws IOException {
        return fetchRelease(repository, requireFineGrainedToken(token));
    }

    static boolean isFineGrainedToken(String token) {
        return token != null && FINE_GRAINED_TOKEN.matcher(token.trim()).matches();
    }

    private static String requireFineGrainedToken(String token) throws IOException {
        if (!isFineGrainedToken(token)) throw new IOException("请输入有效的 GitHub 精细授权令牌。");
        return token.trim();
    }

    private static Release fetchRelease(String repository, String token) throws IOException {
        String canonical = normalizeRepository(repository);
        URI endpoint = URI.create("https://api.github.com/repos/" + canonical + "/releases?per_page=" + RELEASES_PER_PAGE);
        HttpsURLConnection connection = openConnection(endpoint, "application/vnd.github+json", token,
                GitHubReleases::newConnection);
        try {
            int status = status(connection);
            if (token != null && isAuthFailure(status)) throw authorizedAccessFailure();
            if (status == HttpsURLConnection.HTTP_NOT_FOUND) {
                throw new IOException("GitHub 更新仓库未公开、已移动或不存在。");
            }
            if (status != HttpsURLConnection.HTTP_OK) throw new IOException("暂时无法读取 GitHub 发布记录。");
            requireIdentityEncoding(connection);
            if (connection.getContentLengthLong() > MAX_METADATA_BYTES) throw metadataTooLarge();
            try (InputStream input = responseBody(connection)) {
                return parseReleases(canonical, readMetadata(input));
            }
        } finally {
            connection.disconnect();
        }
    }

    static InputStream openAsset(Release release) throws IOException {
        return openAsset(release, null, GitHubReleases::newConnection);
    }

    static InputStream openAsset(Release release, String token) throws IOException {
        return openAsset(release, requireFineGrainedToken(token), GitHubReleases::newConnection);
    }

    static InputStream openAsset(Release release, String token, ConnectionFactory factory) throws IOException {
        URI browserAsset = exactAssetUri(release);
        String authorization = token == null ? null : requireFineGrainedToken(token);
        URI endpoint = authorization == null ? browserAsset : exactAssetApiUri(release);
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            // Always open a new connection for a redirect, even if an origin did not change.
            String requestToken = redirect == 0 ? authorization : null;
            HttpsURLConnection connection = openConnection(endpoint, "application/octet-stream", requestToken, factory);
            boolean handedOff = false;
            try {
                int status = status(connection);
                if (requestToken != null && isAuthFailure(status)) throw authorizedAccessFailure();
                if (status == HttpsURLConnection.HTTP_OK) {
                    requireIdentityEncoding(connection);
                    long contentLength = connection.getContentLengthLong();
                    if (contentLength >= 0 && contentLength != release.size()) throw assetSizeMismatch();
                    InputStream body = responseBody(connection);
                    handedOff = true;
                    return new ExactAssetInputStream(body, release.size(), connection::disconnect);
                }
                if (!isRedirect(status) || redirect == MAX_REDIRECTS) {
                    throw new IOException("无法下载 GitHub 发布的安装包。");
                }
                endpoint = redirectTarget(browserAsset, endpoint, connection.getHeaderField("Location"));
                if (authorization != null && !ASSET_HOSTS.contains(endpoint.getHost().toLowerCase(Locale.ROOT))) {
                    throw unsupportedRedirect();
                }
            } finally {
                if (!handedOff) connection.disconnect();
            }
        }
        throw new IOException("GitHub 安装包的重定向次数超过上限。");
    }

    static Release parseReleases(String canonical, String json) throws IOException {
        try {
            JSONArray list = new JSONArray(json);
            if (list.length() > RELEASES_PER_PAGE) throw metadataTooLarge();
            JSONObject newestApk = null;
            String newestTag = null;
            boolean newestPrerelease = false;
            Instant newestPublished = Instant.MIN;
            for (int index = 0; index < list.length(); index++) {
                JSONObject record = list.getJSONObject(index);
                if (record.optBoolean("draft", true)) continue;
                String tag = record.optString("tag_name", "");
                if (!TAG.matcher(tag).matches()) continue;
                Instant published = publishedAt(record);
                if (published == null || !published.isAfter(newestPublished)) continue;
                JSONArray assets = record.optJSONArray("assets");
                if (assets == null) continue;
                JSONObject apk = uploadedApk(assets);
                if (apk == null) continue;
                newestApk = apk;
                newestTag = tag;
                newestPrerelease = record.optBoolean("prerelease", false);
                newestPublished = published;
            }
            if (newestApk == null) throw new IOException("近期发布中没有可下载的斗之气三段安装包。");
            long size = newestApk.optLong("size", -1);
            if (size <= 0 || size > MAX_ASSET_BYTES) throw new IOException("GitHub 安装包大小超出允许范围。");
            Object identifier = newestApk.get("id");
            if (!(identifier instanceof Integer || identifier instanceof Long) || ((Number) identifier).longValue() <= 0) {
                throw new IOException("GitHub 返回的安装包编号无效。");
            }
            Release release = new Release(canonical, newestTag, assetDigest(newestApk), size, newestPrerelease,
                    ((Number) identifier).longValue());
            if (!sameGitHubAsset(exactAssetUri(release), URI.create(newestApk.getString("browser_download_url")))) {
                throw new IOException("GitHub 安装包地址与所选仓库和发布版本不符。");
            }
            return release;
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("GitHub 发布信息格式无效。");
        }
    }

    private static JSONObject uploadedApk(JSONArray assets) throws JSONException, IOException {
        JSONObject selected = null;
        for (int index = 0; index < assets.length(); index++) {
            JSONObject asset = assets.getJSONObject(index);
            if (!APK_ASSET_NAME.equals(asset.optString("name")) || !"uploaded".equals(asset.optString("state"))) continue;
            if (selected != null) throw new IOException("GitHub 发布中有多个同名安装包。");
            selected = asset;
        }
        return selected;
    }

    private static Instant publishedAt(JSONObject record) {
        try {
            return Instant.parse(record.optString("published_at", ""));
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    private static String assetDigest(JSONObject asset) throws JSONException, IOException {
        if (asset.isNull("digest")) return null;
        String value = asset.getString("digest").toLowerCase(Locale.ROOT);
        if (!value.startsWith("sha256:") || !SHA256.matcher(value.substring(7)).matches()) {
            throw new IOException("GitHub 安装包的 SHA-256 信息无效。");
        }
        return value.substring(7);
    }

    static URI exactAssetUri(Release release) throws IOException {
        try {
            if (release != null && normalizeRepository(release.repository()).equals(release.repository())
                    && release.tag() != null && TAG.matcher(release.tag()).matches()
                    && release.size() > 0 && release.size() <= MAX_ASSET_BYTES
                    && (release.sha256() == null || SHA256.matcher(release.sha256()).matches())) {
                return URI.create("https://github.com/" + release.repository() + "/releases/download/"
                        + release.tag() + "/" + APK_ASSET_NAME);
            }
        } catch (IllegalArgumentException invalid) {
            // Report malformed metadata without disclosing endpoint text.
        }
        throw new IOException("GitHub 安装包元数据无效。");
    }

    private static URI exactAssetApiUri(Release release) throws IOException {
        if (release.assetId() <= 0) throw new IOException("GitHub 返回的安装包编号无效。");
        return URI.create("https://api.github.com/repos/" + release.repository() + "/releases/assets/" + release.assetId());
    }

    static URI redirectTarget(URI initial, URI current, String location) throws IOException {
        if (location != null && location.length() <= MAX_REDIRECT_LENGTH) {
            try {
                URI next = current.resolve(location);
                String host = next.getHost();
                if (!next.equals(current) && isHttps(next)
                        && next.toASCIIString().length() <= MAX_REDIRECT_LENGTH
                        && (sameGitHubAsset(initial, next)
                        || (ASSET_HOSTS.contains(host.toLowerCase(Locale.ROOT))
                        && next.getRawPath() != null && next.getRawPath().length() > 1
                        && next.getRawPath().equals(next.normalize().getRawPath())))) {
                    return next;
                }
            } catch (IllegalArgumentException invalid) {
                // The signed location may contain a temporary token; never include it in errors.
            }
        }
        throw unsupportedRedirect();
    }

    private static boolean sameGitHubAsset(URI expected, URI actual) {
        if (!isHttps(actual) || !"github.com".equalsIgnoreCase(actual.getHost()) || actual.getRawQuery() != null) {
            return false;
        }
        String path = actual.getRawPath();
        if (path == null) return false;
        // A tag containing a SemVer build suffix may have its literal '+' encoded.
        path = path.replace("%2B", "+").replace("%2b", "+");
        String expectedPath = expected.getRawPath();
        int repositoryEnd = expectedPath.indexOf('/', expectedPath.indexOf('/', 1) + 1);
        return path.length() == expectedPath.length()
                && path.regionMatches(true, 0, expectedPath, 0, repositoryEnd)
                && path.substring(repositoryEnd).equals(expectedPath.substring(repositoryEnd));
    }

    private static boolean isHttps(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && uri.getRawUserInfo() == null && uri.getRawFragment() == null;
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static HttpsURLConnection newConnection(URI uri) throws IOException {
        return (HttpsURLConnection) uri.toURL().openConnection();
    }

    private static HttpsURLConnection openConnection(URI uri, String accept, String token, ConnectionFactory factory)
            throws IOException {
        HttpsURLConnection connection = null;
        boolean apiOrigin = isHttps(uri) && "api.github.com".equalsIgnoreCase(uri.getHost());
        if (token != null && !apiOrigin) throw new IOException("拒绝向非 GitHub API 地址发送令牌。");
        try {
            connection = factory.connect(uri);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(READ_TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "DouzhiqiSanduan-Android-Updates");
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (apiOrigin) connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION);
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
            return connection;
        } catch (IOException | RuntimeException unavailable) {
            if (connection != null) connection.disconnect();
            throw new IOException("无法连接 GitHub 更新服务。");
        }
    }

    private static boolean isAuthFailure(int status) {
        return status == HttpsURLConnection.HTTP_UNAUTHORIZED || status == HttpsURLConnection.HTTP_FORBIDDEN
                || status == HttpsURLConnection.HTTP_NOT_FOUND;
    }

    private static IOException authorizedAccessFailure() {
        return new IOException("无法读取私有 GitHub 发布。请核对仓库访问权限和 Contents 读取权限。");
    }

    private static IOException unsupportedRedirect() {
        return new IOException("GitHub 安装包重定向到了未受支持的地址。");
    }

    private static int status(HttpsURLConnection connection) throws IOException {
        try {
            return connection.getResponseCode();
        } catch (IOException unavailable) {
            throw new IOException("无法获取 GitHub 更新响应。");
        }
    }

    private static InputStream responseBody(HttpsURLConnection connection) throws IOException {
        try {
            return connection.getInputStream();
        } catch (IOException unavailable) {
            throw new IOException("无法读取 GitHub 更新内容。");
        }
    }

    private static void requireIdentityEncoding(HttpsURLConnection connection) throws IOException {
        String encoding = connection.getContentEncoding();
        if (encoding != null && !"identity".equalsIgnoreCase(encoding)) {
            throw new IOException("GitHub 更新响应使用了未受支持的内容编码。");
        }
    }

    private static String readMetadata(InputStream input) throws IOException {
        long start = System.nanoTime();
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = readMetadataChunk(input, buffer)) != -1) {
            if (count > MAX_METADATA_BYTES - result.size()) throw metadataTooLarge();
            if (count == 0 || System.nanoTime() - start > METADATA_TIMEOUT_NANOS) {
                throw new IOException("读取 GitHub 发布记录超时。");
            }
            result.write(buffer, 0, count);
        }
        return new String(result.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int readMetadataChunk(InputStream input, byte[] buffer) throws IOException {
        try {
            return input.read(buffer);
        } catch (IOException unavailable) {
            throw new IOException("无法读取 GitHub 发布记录。");
        }
    }

    private static IllegalArgumentException invalidRepository() {
        return new IllegalArgumentException("请输入有效的 GitHub owner/repo 或仓库主页地址。");
    }

    private static IOException metadataTooLarge() {
        return new IOException("GitHub 发布记录超过大小上限。");
    }

    private static IOException assetSizeMismatch() {
        return new IOException("GitHub 安装包长度与发布信息不符。");
    }

    @FunctionalInterface
    interface ConnectionFactory {
        HttpsURLConnection connect(URI uri) throws IOException;
    }

    record Release(String repository, String tag, String sha256, long size, boolean prerelease, long assetId) {
        Release(String repository, String tag, String sha256, long size, boolean prerelease) {
            this(repository, tag, sha256, size, prerelease, 0);
        }
    }

    static final class ExactAssetInputStream extends InputStream {
        private final InputStream source;
        private final Runnable disconnect;
        private long remaining;
        private boolean complete;
        private boolean closed;

        ExactAssetInputStream(InputStream source, long expected, Runnable disconnect) {
            this.source = source;
            this.remaining = expected;
            this.disconnect = disconnect;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, buffer.length);
            if (closed) throw new IOException("安装包下载已关闭。");
            if (length == 0) return 0;
            if (complete) return -1;
            int count;
            try {
                count = remaining == 0 ? source.read() : source.read(buffer, offset, (int) Math.min(remaining, length));
            } catch (IOException unavailable) {
                throw new IOException("读取 GitHub 安装包失败。");
            }
            if (remaining == 0) {
                if (count != -1) throw assetSizeMismatch();
                complete = true;
                return -1;
            }
            if (count <= 0 || count > remaining) throw assetSizeMismatch();
            remaining -= count;
            return count;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            try {
                source.close();
            } catch (IOException unavailable) {
                throw new IOException("关闭 GitHub 安装包下载时出错。");
            } finally {
                disconnect.run();
            }
        }
    }
}
