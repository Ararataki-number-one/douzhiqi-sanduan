package org.fingerprintphone.mvp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

public final class EntryIpv4ResolverTest {
    private static final String HOST = "relay.example.com";
    private static final byte[] QUESTION_OWNER = {(byte) 0xc0, 12};
    private static final byte[] EXAMPLE_SUFFIX = {(byte) 0xc0, 18};
    private static final byte[] FIRST_PUBLIC = {8, 8, 4, 4};
    private static final byte[] SECOND_PUBLIC = {9, 9, 9, 9};
    private static final byte[] FAKE = {(byte) 198, 18, 4, 5};

    private EntryIpv4ResolverTest() { }

    public static void main(String[] args) throws Exception {
        packetValidation();
        addressPolicy();
        transportPolicy();
        deadlinePolicy();
        System.out.println("PASS dev30 entry IPv4 resolver: DNS question/CNAME, public filter/cap, HTTPS fallback and bounded waits");
    }

    private static void packetValidation() throws Exception {
        byte[] query = EntryIpv4Resolver.query(HOST);
        check(Arrays.equals(Arrays.copyOf(query, 12), new byte[]{0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0}), "A query header");
        check(Arrays.equals(Arrays.copyOfRange(query, query.length - 5, query.length), new byte[]{0, 0, 1, 0, 1}), "A/IN query");
        byte[] alias = concat(new byte[]{4, 'e', 'd', 'g', 'e'}, EXAMPLE_SUFFIX);
        byte[] unrelated = name("other.example.com");
        byte[] linked = response(0, rr(QUESTION_OWNER, 5, alias), rr(unrelated, 1, SECOND_PUBLIC), rr(alias, 1, FIRST_PUBLIC));
        check(first(linked).equals("8.8.4.4"), "only terminal matching CNAME answer");
        check(EntryIpv4Resolver.parseAnswer(response(1, rr(QUESTION_OWNER, 1, SECOND_PUBLIC)), HOST).isEmpty(),
                "ignore address in additional records");
        reject(() -> EntryIpv4Resolver.parseAnswer(linked, "other.example.com"), "wrong question");
        reject(() -> EntryIpv4Resolver.parseAnswer(Arrays.copyOf(linked, linked.length - 1), HOST), "short packet");
        reject(() -> EntryIpv4Resolver.parseAnswer(Arrays.copyOf(linked, linked.length + 1), HOST), "trailing bytes");
        int[] malformedOffsets = {0, 2, query.length - 1, query.length - 3};
        for (int offset : malformedOffsets) {
            byte[] broken = linked.clone();
            broken[offset] ^= 2;
            reject(() -> EntryIpv4Resolver.parseAnswer(broken, HOST), "mismatched ID, flags, class or type");
        }
        byte[] ednsError = rr(new byte[]{0}, 41, new byte[0]);
        ednsError[5] = 1;
        reject(() -> EntryIpv4Resolver.parseAnswer(response(1, ednsError), HOST), "nonzero extended RCODE");
        reject(() -> EntryIpv4Resolver.parseAnswer(response(0, rr(QUESTION_OWNER, 5, QUESTION_OWNER)), HOST), "CNAME loop");
        reject(() -> EntryIpv4Resolver.parseAnswer(response(0, rr(QUESTION_OWNER, 5, alias), rr(QUESTION_OWNER, 5, unrelated)), HOST),
                "conflicting aliases");
        reject(() -> EntryIpv4Resolver.parseAnswer(response(0, rr(QUESTION_OWNER, 5, alias), rr(QUESTION_OWNER, 1, FAKE)), HOST),
                "CNAME cannot also have an A record");
        byte[] malformedPointer = {(byte) 0xc0, (byte) 0xff};
        reject(() -> EntryIpv4Resolver.parseAnswer(response(0, rr(malformedPointer, 1, FIRST_PUBLIC)), HOST), "bad compression pointer");
    }

    private static void addressPolicy() throws Exception {
        String[] blocked = {"0.1.2.3", "10.1.2.3", "100.64.2.3", "127.1.2.3", "169.254.2.3", "172.31.2.3", "192.0.0.8",
                "192.0.2.3", "192.88.99.1", "192.168.2.3", "198.18.2.3", "198.19.2.3", "198.51.100.3", "203.0.113.3",
                "224.1.2.3", "250.1.2.3", "255.255.255.255"};
        for (String address : blocked) {
            byte[] wire = new byte[4];
            String[] parts = address.split("\\.");
            for (int index = 0; index < wire.length; index++) wire[index] = (byte) Integer.parseInt(parts[index]);
            check(EntryIpv4Resolver.parseAnswer(response(0, rr(QUESTION_OWNER, 1, wire)), HOST).isEmpty(), "special-use answer rejected");
        }
        byte[] multiple = response(0, rr(QUESTION_OWNER, 1, FAKE), rr(QUESTION_OWNER, 1, FIRST_PUBLIC),
                rr(QUESTION_OWNER, 1, FIRST_PUBLIC), rr(QUESTION_OWNER, 1, SECOND_PUBLIC),
                rr(QUESTION_OWNER, 1, new byte[]{1, 1, 1, 1}), rr(QUESTION_OWNER, 1, new byte[]{4, 2, 2, 2}),
                rr(QUESTION_OWNER, 1, new byte[]{8, 8, 8, 8}));
        var addresses = EntryIpv4Resolver.parseAnswer(multiple, HOST);
        check(addresses.stream().map(InetAddress::getHostAddress).toList().equals(List.of("8.8.4.4", "9.9.9.9", "1.1.1.1", "4.2.2.2")),
                "ordered, deduplicated answer capped at four");
    }

    private static void transportPolicy() throws Exception {
        List<FakeHttps> calls = new ArrayList<>();
        var resolved = EntryIpv4Resolver.resolveUsing("ReLaY.Example.COM.", (url, proxy) -> {
            check(proxy == Proxy.NO_PROXY && "https".equals(url.getProtocol()) && "/dns-query".equals(url.getPath()), "numeric HTTPS only");
            boolean first = calls.isEmpty();
            var call = new FakeHttps(url, 200, "application/dns-message", response(0, rr(QUESTION_OWNER, 1, first ? FAKE : FIRST_PUBLIC)));
            calls.add(call);
            return call;
        });
        check(calls.size() == 2 && calls.get(0).getURL().getHost().equals("1.1.1.1")
                && calls.get(1).getURL().getHost().equals("223.5.5.5"), "ordered HTTPS fallback");
        check(resolved.size() == 1 && "8.8.4.4".equals(resolved.get(0).getHostAddress()), "alternate accepted after fake answer");
        for (FakeHttps call : calls) {
            check(call.closed && !call.getInstanceFollowRedirects() && !call.getUseCaches() && "POST".equals(call.getRequestMethod()),
                    "explicit no redirects or cached cross-network answer");
            check("application/dns-message".equals(call.getRequestProperty("Accept"))
                    && Arrays.equals(call.sent.toByteArray(), EntryIpv4Resolver.query(HOST)), "only selected entry's A question sent");
        }
        calls.clear();
        check(EntryIpv4Resolver.resolveUsing(HOST, (url, proxy) -> {
            check(calls.isEmpty(), "successful first resolver stops");
            var call = new FakeHttps(url, 200, "application/dns-message; test=1", response(0, rr(QUESTION_OWNER, 1, SECOND_PUBLIC)));
            calls.add(call);
            return call;
        }).size() == 1, "valid first resolver returned");
        calls.clear();
        check(EntryIpv4Resolver.resolveUsing(HOST, (url, proxy) -> {
            var call = new FakeHttps(url, calls.isEmpty() ? 302 : 200, "text/plain", new byte[0]);
            calls.add(call);
            return call;
        }).isEmpty(), "redirect and incorrect content type rejected");
        check(calls.size() == 2 && calls.stream().noneMatch(call -> call.read), "bad HTTP responses not consumed");
        check(EntryIpv4Resolver.resolve(null, HOST).isEmpty(), "no default network when physical network absent");
        calls.clear();
        for (String invalid : List.of("198.18.0.1", "foo.local", "one-label", "https://relay.example.com", "::1")) {
            check(EntryIpv4Resolver.resolveUsing(invalid, (url, proxy) -> { throw new AssertionError("invalid host opened a connection"); }).isEmpty(),
                    "no unsupported hostname query");
        }
    }

    private static void deadlinePolicy() throws Exception {
        CountDownLatch allowCleanup = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        long start = System.nanoTime();
        try {
            check(EntryIpv4Resolver.resolveUsing(HOST, (url, proxy) -> {
                started.countDown();
                boolean finished = false;
                while (!finished) {
                    try {
                        allowCleanup.await();
                        finished = true;
                    } catch (InterruptedException ignored) {
                        // Simulate a blocking platform call that does not honor interrupt.
                    }
                }
                throw new IOException();
            }).isEmpty(), "stalled platform call returns empty");
            check(started.getCount() == 0 && System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(4_500),
                    "both resolver attempts with bounded caller wait");
        } finally {
            allowCleanup.countDown();
        }
    }

    private static String first(byte[] answer) throws IOException {
        return EntryIpv4Resolver.parseAnswer(answer, HOST).get(0).getHostAddress();
    }

    private static byte[] response(int additional, byte[]... records) {
        byte[] query = EntryIpv4Resolver.query(HOST);
        query[2] = (byte) 0x81;
        query[3] = (byte) 0x80;
        query[7] = (byte) (records.length - additional);
        query[11] = (byte) additional;
        return concat(query, concat(records));
    }

    private static byte[] rr(byte[] owner, int type, byte[] body) {
        return concat(owner, new byte[]{0, (byte) type, 0, 1, 0, 0, 0, 60, 0, (byte) body.length}, body);
    }

    private static byte[] name(String name) {
        return Arrays.copyOfRange(EntryIpv4Resolver.query(name), 12, EntryIpv4Resolver.query(name).length - 4);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] part : parts) output.writeBytes(part);
        return output.toByteArray();
    }

    private static void check(boolean condition, String context) {
        if (!condition) throw new AssertionError(context);
    }

    private static void reject(Attempt test, String context) throws Exception {
        try {
            test.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError(context);
    }

    @FunctionalInterface
    private interface Attempt { void run() throws Exception; }

    private static final class FakeHttps extends HttpsURLConnection {
        private final int status;
        private final String mime;
        private final byte[] reply;
        private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        private boolean closed;
        private boolean read;

        FakeHttps(URL url, int status, String mime, byte[] reply) {
            super(url);
            this.status = status;
            this.mime = mime;
            this.reply = reply;
        }

        @Override public OutputStream getOutputStream() { return sent; }
        @Override public InputStream getInputStream() { read = true; return new ByteArrayInputStream(reply); }
        @Override public int getResponseCode() { return status; }
        @Override public String getContentType() { return mime; }
        @Override public long getContentLengthLong() { return reply.length; }
        @Override public void connect() { }
        @Override public void disconnect() { closed = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return "fixture"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
    }
}
