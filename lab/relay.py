"""Fixed-path TCP relay for an operator-controlled, probe-only network."""

import argparse
from contextlib import contextmanager
from dataclasses import asdict, dataclass
from ipaddress import IPv4Address
import json
import select
import socket
from socketserver import BaseRequestHandler, ThreadingTCPServer
import struct
from threading import Event, Lock, Thread

TIMEOUT = 3
SOCKS_VERSION = 5
CONNECT = 1
IPv4 = 1
NO_AUTH = 0
FAILURE = b"\x05\x01\x00\x01\x00\x00\x00\x00\x00\x00"
SUCCESS = b"\x05\x00\x00\x01\x00\x00\x00\x00\x00\x00"


@dataclass(frozen=True)
class Connection:
    hop: str
    inbound_local: tuple
    inbound_peer: tuple
    outbound_local: tuple
    outbound_peer: tuple


def address(value):
    host, separator, port = value.rpartition(":")
    try:
        number = int(port) if separator else 0
        if not 1 <= number <= 65535:
            raise ValueError
        return str(IPv4Address(host)), number
    except ValueError:
        raise argparse.ArgumentTypeError("expected numeric IPv4:port") from None


def read_exact(stream, size):
    result = bytearray()
    while len(result) < size:
        data = stream.recv(size - len(result))
        if not data:
            raise EOFError
        result.extend(data)
    return bytes(result)


def request_socks_connection(stream, destination):
    stream.sendall(bytes((SOCKS_VERSION, 1, NO_AUTH)))
    if read_exact(stream, 2) != bytes((SOCKS_VERSION, NO_AUTH)):
        raise OSError("SOCKS5 method rejected")
    host, port = destination
    encoded = IPv4Address(host).packed + struct.pack("!H", port)
    stream.sendall(bytes((SOCKS_VERSION, CONNECT, 0, IPv4)) + encoded)
    if read_exact(stream, 4) != bytes((SOCKS_VERSION, 0, 0, IPv4)):
        raise OSError("SOCKS5 CONNECT rejected")
    read_exact(stream, 6)


def receive_socks_request(stream):
    version, length = read_exact(stream, 2)
    if version != SOCKS_VERSION or not length:
        raise OSError("invalid SOCKS5 greeting")
    if NO_AUTH not in read_exact(stream, length):
        stream.sendall(bytes((SOCKS_VERSION, 255)))
        raise OSError("SOCKS5 method unavailable")
    stream.sendall(bytes((SOCKS_VERSION, NO_AUTH)))
    if read_exact(stream, 4) != bytes((SOCKS_VERSION, CONNECT, 0, IPv4)):
        raise OSError("only IPv4 CONNECT is supported")
    return str(IPv4Address(read_exact(stream, 4))), struct.unpack("!H", read_exact(stream, 2))[0]


def bridge(left, right, stopping):
    destinations = {left: right, right: left}
    while destinations and not stopping.is_set():
        readers, _, _ = select.select(list(destinations), [], [], 0.1)
        for reader in readers:
            data = reader.recv(16384)
            if data:
                destinations[reader].sendall(data)
            else:
                destinations.pop(reader).shutdown(socket.SHUT_WR)


class Relay(ThreadingTCPServer):
    def __init__(
        self, listen, target, *, egress=None, allowed_entry=None, source_ip=None, observe=None
    ):
        if (egress is None) == (allowed_entry is None):
            raise ValueError("choose an entry with fixed egress or an egress with fixed entry source")
        self.target = target
        self.egress = egress
        self.allowed_entry = allowed_entry
        self.source_ip = source_ip
        self.observe = observe
        self.stopping = Event()
        self.lock = Lock()
        self.active_sockets = set()
        super().__init__(listen, Handler)

    @contextmanager
    def track(self, stream):
        with stream:
            with self.lock:
                if self.stopping.is_set():
                    raise OSError("relay stopping")
                self.active_sockets.add(stream)
            try:
                yield stream
            finally:
                with self.lock:
                    self.active_sockets.discard(stream)

    def dial(self, endpoint):
        source = (self.source_ip, 0) if self.source_ip else None
        return socket.create_connection(endpoint, timeout=TIMEOUT, source_address=source)

    def close_sessions(self):
        self.stopping.set()
        with self.lock:
            for stream in self.active_sockets:
                try:
                    stream.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass


class Handler(BaseRequestHandler):
    def handle(self):
        relay = self.server
        try:
            with relay.track(self.request) as inbound:
                inbound.settimeout(TIMEOUT)
                if relay.egress is None:
                    self.serve_egress(inbound)
                else:
                    self.serve_entry(inbound)
        except (OSError, EOFError, ValueError):
            # A failed setup or a broken stream ends the session. No alternate dial path exists.
            pass

    def serve_entry(self, inbound):
        relay = self.server
        with relay.track(relay.dial(relay.egress)) as outbound:
            request_socks_connection(outbound, relay.target)
            self.forward("entry", inbound, outbound)

    def serve_egress(self, inbound):
        relay = self.server
        if inbound.getpeername()[0] != relay.allowed_entry:
            return
        try:
            if receive_socks_request(inbound) != relay.target:
                raise OSError("destination outside the probe route")
            outbound = relay.dial(relay.target)
        except (OSError, EOFError):
            inbound.sendall(FAILURE)
            return
        with relay.track(outbound):
            inbound.sendall(SUCCESS)
            self.forward("egress", inbound, outbound)

    def forward(self, hop, inbound, outbound):
        relay = self.server
        if relay.observe:
            relay.observe(Connection(
                hop,
                inbound.getsockname(), inbound.getpeername(),
                outbound.getsockname(), outbound.getpeername(),
            ))
        bridge(inbound, outbound, relay.stopping)


@contextmanager
def running(relay):
    def serve():
        relay.serve_forever(poll_interval=0.05)

    thread = Thread(target=serve)
    thread.start()
    try:
        yield relay
    finally:
        relay.close_sessions()
        relay.shutdown()
        relay.server_close()
        thread.join()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--listen", required=True, type=address)
    parser.add_argument("--target", required=True, type=address)
    parser.add_argument("--source-ip", type=IPv4Address)
    role = parser.add_mutually_exclusive_group(required=True)
    role.add_argument("--egress", type=address)
    role.add_argument("--allowed-entry-source", type=IPv4Address)
    args = parser.parse_args()
    if args.listen in (args.target, args.egress) or args.egress == args.target:
        parser.error("the listener, SOCKS5 egress and probe must be distinct endpoints")

    relay = Relay(
        args.listen,
        args.target,
        egress=args.egress,
        allowed_entry=str(args.allowed_entry_source) if args.allowed_entry_source else None,
        source_ip=str(args.source_ip) if args.source_ip else None,
        observe=lambda event: print(json.dumps(asdict(event)), flush=True),
    )
    try:
        relay.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        relay.close_sessions()
        relay.server_close()


if __name__ == "__main__":
    main()
