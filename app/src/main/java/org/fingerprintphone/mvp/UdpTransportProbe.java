package org.fingerprintphone.mvp;

import android.net.InetAddresses;
import android.net.Network;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** One bounded echo over the caller's already verified Android VPN. */
final class UdpTransportProbe {
    private static final int PORT = 443;
    private static final int TIMEOUT_MILLIS = 1_800;
    private static final byte[] PROTOCOL_HEADER = "DZQUDP1\n".getBytes(StandardCharsets.US_ASCII);

    enum Outcome { ECHO, NO_REPLY, WRONG_REPLY, ROUTE_CHANGED, SOCKET_ERROR }

    record Result(Outcome outcome, long elapsedMillis) {}

    private UdpTransportProbe() {}

    static InetAddress parseEndpoint(String text) {
        String value = text.trim();
        if (value.length() > 64 || value.contains("%")) throw new IllegalArgumentException("Invalid address");
        InetAddress address = InetAddresses.parseNumericAddress(value);
        if (address.isAnyLocalAddress() || address.isLinkLocalAddress() || address.isLoopbackAddress()
                || address.isMulticastAddress() || "255.255.255.255".equals(address.getHostAddress())) {
            throw new IllegalArgumentException("Unsupported endpoint");
        }
        return address;
    }

    static Result sample(Network network, InetAddress address, BooleanSupplier routeStillCurrent) {
        byte[] request = new byte[PROTOCOL_HEADER.length + 16];
        new SecureRandom().nextBytes(request);
        System.arraycopy(PROTOCOL_HEADER, 0, request, 0, PROTOCOL_HEADER.length);
        byte[] response = new byte[request.length + 1];
        long start = SystemClock.elapsedRealtime();
        Outcome result;
        try (DatagramSocket socket = new DatagramSocket()) {
            network.bindSocket(socket);
            socket.connect(new InetSocketAddress(address, PORT));
            socket.setSoTimeout(TIMEOUT_MILLIS);
            if (!routeStillCurrent.getAsBoolean()) return new Result(Outcome.ROUTE_CHANGED, 0);
            socket.send(new DatagramPacket(request, request.length));
            DatagramPacket reply = new DatagramPacket(response, response.length);
            socket.receive(reply);
            result = reply.getLength() == request.length
                    && Arrays.equals(request, Arrays.copyOf(response, request.length))
                    ? Outcome.ECHO : Outcome.WRONG_REPLY;
        } catch (SocketTimeoutException | PortUnreachableException unavailable) {
            result = Outcome.NO_REPLY;
        } catch (IOException | RuntimeException unavailable) {
            result = Outcome.SOCKET_ERROR;
        }
        if (!routeStillCurrent.getAsBoolean()) result = Outcome.ROUTE_CHANGED;
        return new Result(result, SystemClock.elapsedRealtime() - start);
    }
}
