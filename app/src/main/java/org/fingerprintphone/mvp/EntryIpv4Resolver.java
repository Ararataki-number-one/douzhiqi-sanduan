package org.fingerprintphone.mvp;

import android.net.Network;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.IDN;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** Bounded DoH bootstrap for one entry server, on the caller's validated physical Network. */
final class EntryIpv4Resolver {
    private static final String DNS_MESSAGE = "application/dns-message";
    private static final List<URI> RESOLVERS = List.of(
            URI.create("https://1.1.1.1/dns-query"), URI.create("https://223.5.5.5/dns-query"));
    private static final Pattern HOST_LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final int MAX_REPLY_BYTES = 16_384;
    private static final int MAX_RECORDS = 128;
    private static final int MAX_ADDRESSES = 4;
    private static final int RESOLVER_TIMEOUT_MS = 1_400;
    private static final int IO_TIMEOUT_MS = 1_100;
    private static final int OVERALL_TIMEOUT_MS = 2_900;
    private static final int A = 1;
    private static final int IN = 1;
    private static final int CNAME = 5;
    private static final int OPT = 41;
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(0, 2, 20, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread worker = new Thread(task, "entry-ipv4-doh");
                worker.setDaemon(true);
                return worker;
            });

    private EntryIpv4Resolver() { }

    /** Call on a worker. The caller must select and recheck a non-VPN underlying network. */
    static List<InetAddress> resolve(Network physical, String nodeHost) {
        if (physical == null) return List.of();
        return resolveUsing(nodeHost, physical::openConnection);
    }

    @FunctionalInterface
    interface ConnectionSource {
        URLConnection open(URL url, Proxy proxy) throws IOException;
    }

    static List<InetAddress> resolveUsing(String nodeHost, ConnectionSource source) {
        String host;
        try {
            host = normalizeHost(nodeHost);
        } catch (IOException invalid) {
            return List.of();
        }
        byte[] query = query(host);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OVERALL_TIMEOUT_MS);
        for (URI resolver : RESOLVERS) {
            long waitNanos = Math.min(deadline - System.nanoTime(), TimeUnit.MILLISECONDS.toNanos(RESOLVER_TIMEOUT_MS));
            if (waitNanos <= 0 || Thread.currentThread().isInterrupted()) break;
            long attemptDeadline = Math.min(deadline, System.nanoTime() + waitNanos);
            Future<List<InetAddress>> pending;
            try {
                pending = WORKERS.submit(() -> lookup(source, resolver, host, query, attemptDeadline));
            } catch (RejectedExecutionException busy) {
                return List.of();
            }
            try {
                List<InetAddress> addresses = pending.get(Math.max(1, attemptDeadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (!addresses.isEmpty() && System.nanoTime() - attemptDeadline < 0) return addresses;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return List.of();
            } catch (ExecutionException | TimeoutException unavailable) {
                // Try the configured alternate without logging request details or exception text.
            } finally {
                // URLConnection cancellation is best-effort. The bounded pool admits no waiting queue.
                pending.cancel(true);
            }
        }
        return List.of();
    }

    private static List<InetAddress> lookup(ConnectionSource source, URI resolver, String host,
                                            byte[] query, long deadline) throws IOException {
        ioTimeout(deadline);
        if (!(source.open(resolver.toURL(), Proxy.NO_PROXY) instanceof HttpsURLConnection connection)) return List.of();
        try {
            connection.setConnectTimeout(ioTimeout(deadline));
            connection.setReadTimeout(ioTimeout(deadline));
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept", DNS_MESSAGE);
            connection.setRequestProperty("Content-Type", DNS_MESSAGE);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Connection", "close");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(query.length);
            try (OutputStream output = connection.getOutputStream()) {
                ioTimeout(deadline);
                output.write(query);
            }
            if (connection.getResponseCode() != HttpsURLConnection.HTTP_OK) return List.of();
            String contentType = connection.getContentType();
            if (contentType == null || !DNS_MESSAGE.equalsIgnoreCase(contentType.split(";", 2)[0].trim())
                    || connection.getContentLengthLong() > MAX_REPLY_BYTES) return List.of();
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] chunk = new byte[2_048];
                for (int read; (read = input.read(chunk)) != -1;) {
                    ioTimeout(deadline);
                    require(read <= MAX_REPLY_BYTES - body.size());
                    body.write(chunk, 0, read);
                }
                ioTimeout(deadline);
                return parseAnswer(body.toByteArray(), host);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static int ioTimeout(long deadline) throws SocketTimeoutException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException();
        return (int) Math.max(1, Math.min(IO_TIMEOUT_MS, TimeUnit.NANOSECONDS.toMillis(remaining)));
    }

    private static String normalizeHost(String value) throws IOException {
        require(value != null && !value.isEmpty() && value.length() <= 254);
        String host;
        try {
            host = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException malformed) {
            throw new IOException();
        }
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        String[] labels = host.split("\\.", -1);
        require(host.length() <= 253 && labels.length >= 2);
        String suffix = labels[labels.length - 1];
        require(suffix.chars().anyMatch(letter -> letter >= 'a' && letter <= 'z')
                && !Set.of("local", "localhost", "onion", "invalid", "test", "alt").contains(suffix)
                && !host.equals("home.arpa") && !host.endsWith(".home.arpa"));
        for (String label : labels) require(HOST_LABEL.matcher(label).matches());
        return host;
    }

    static byte[] query(String host) {
        var packet = new ByteArrayOutputStream();
        // ID zero is recommended for application/dns-message (RFC 8484, section 4.1).
        byte[] header = new byte[]{0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0};
        packet.write(header, 0, header.length);
        for (String label : host.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
            packet.write(bytes.length);
            packet.write(bytes, 0, bytes.length);
        }
        byte[] questionType = new byte[]{0, 0, A, 0, IN};
        packet.write(questionType, 0, questionType.length);
        return packet.toByteArray();
    }

    static List<InetAddress> parseAnswer(byte[] body, String question) throws IOException {
        ByteBuffer packet = ByteBuffer.wrap(body);
        require(body.length >= 12 && body.length <= MAX_REPLY_BYTES && readU16(packet) == 0);
        int flags = readU16(packet);
        // Require a standard, complete, successful reply with exactly the A/IN question we sent.
        require((flags & 0xfa4f) == 0x8000 && readU16(packet) == 1);
        int answers = readU16(packet), authority = readU16(packet), additional = readU16(packet);
        int records = answers + authority + additional;
        require(records <= MAX_RECORDS && question.equals(readName(packet)) && readU16(packet) == A && readU16(packet) == IN);
        var aliases = new HashMap<String, String>();
        var ownersWithA = new HashSet<String>();
        var addresses = new HashMap<String, LinkedHashSet<InetAddress>>();
        for (int index = 0; index < records; index++) {
            String owner = readName(packet);
            int type = readU16(packet), recordClass = readU16(packet);
            require(packet.remaining() >= 6);
            int ttl = packet.getInt();
            int length = readU16(packet);
            require(length <= packet.remaining());
            int end = packet.position() + length;
            if (index < answers && recordClass == IN && type == CNAME) {
                String target = readName(packet);
                require(packet.position() == end && !target.isEmpty());
                String previous = aliases.putIfAbsent(owner, target);
                require(previous == null || previous.equals(target));
            } else if (index < answers && recordClass == IN && type == A) {
                require(length == 4);
                ownersWithA.add(owner);
                byte[] address = new byte[4];
                packet.get(address);
                if (publicAddress(address)) addresses.computeIfAbsent(owner, unused -> new LinkedHashSet<>())
                        .add(InetAddress.getByAddress(address));
            } else if (type == OPT) {
                require(index >= answers + authority && owner.isEmpty() && (ttl >>> 24) == 0);
            }
            packet.position(end);
        }
        require(!packet.hasRemaining());
        var visited = new HashSet<String>();
        String owner = question;
        while (aliases.containsKey(owner)) {
            require(visited.size() < 16 && visited.add(owner) && !ownersWithA.contains(owner));
            owner = normalizeHost(aliases.get(owner));
        }
        LinkedHashSet<InetAddress> accepted = addresses.get(owner);
        if (accepted == null) return List.of();
        var result = new ArrayList<InetAddress>(MAX_ADDRESSES);
        for (InetAddress address : accepted) {
            result.add(address);
            if (result.size() == MAX_ADDRESSES) break;
        }
        return Collections.unmodifiableList(result);
    }

    private static int readU16(ByteBuffer packet) throws IOException {
        require(packet.remaining() >= 2);
        return Short.toUnsignedInt(packet.getShort());
    }

    private static String readName(ByteBuffer packet) throws IOException {
        int index = packet.position(), resume = -1;
        StringBuilder name = new StringBuilder();
        for (int step = 0; step < 128; step++) {
            require(index < packet.limit());
            int length = Byte.toUnsignedInt(packet.get(index++));
            if (length == 0) {
                packet.position(resume < 0 ? index : resume);
                return name.toString();
            }
            if ((length & 0xc0) == 0xc0) {
                require(index < packet.limit());
                int target = ((length & 0x3f) << 8) | Byte.toUnsignedInt(packet.get(index++));
                require(target >= 12 && target < index - 2);
                if (resume < 0) resume = index;
                index = target;
                continue;
            }
            require(length <= 63 && index + length <= packet.limit());
            if (name.length() != 0) name.append('.');
            for (int count = 0; count < length; count++) {
                char character = Character.toLowerCase((char) Byte.toUnsignedInt(packet.get(index++)));
                require((character >= 'a' && character <= 'z') || (character >= '0' && character <= '9')
                        || character == '-' || character == '_');
                name.append(character);
            }
            require(name.length() <= 253);
        }
        throw new IOException();
    }

    private static boolean publicAddress(byte[] address) {
        int a = Byte.toUnsignedInt(address[0]), b = Byte.toUnsignedInt(address[1]), c = Byte.toUnsignedInt(address[2]);
        if (a == 0 || a == 10 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b <= 127)
                || (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31)) return false;
        if (a == 192 && ((b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99) || b == 168)) return false;
        if (a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100))) return false;
        return !(a == 203 && b == 0 && c == 113);
    }

    private static void require(boolean condition) throws IOException {
        if (!condition) throw new IOException();
    }
}
