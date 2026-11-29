"""Exercise the relays' real TCP path using independent loopback sockets."""

from contextlib import ExitStack
from http.client import HTTPConnection, HTTPException, HTTPResponse
import json
import os
from pathlib import Path
from queue import Queue
import socket
import ssl
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread
import unittest
from uuid import uuid4

from probe import ProbeServer
from relay import FAILURE, Relay, read_exact, request_socks_connection, running

CLIENT = "127.0.0.1"
ENTRY = "127.0.0.2"
EGRESS = "127.0.0.3"


class FixedChainTest(unittest.TestCase):
    def setUp(self):
        self.stack = ExitStack() 
        self.endpoint_events = Queue()
        self.endpoint_connections = Queue()
        self.hop_events = Queue()
        self.endpoint = ProbeServer(
            (CLIENT, 0),
            observe=lambda nonce, source: self.endpoint_events.put((nonce, source)),
            observe_connection=self.endpoint_connections.put,
        )
        self.addCleanup(self.endpoint.server_close)
        server = Thread(target=self.endpoint.serve_forever, kwargs={"poll_interval": 0.05})
        server.start()
        self.addCleanup(server.join)
        self.addCleanup(self.endpoint.shutdown)
        self.addCleanup(self.stack.close)
        self.egress = Relay(
            (CLIENT, 0),
            self.endpoint.server_address,
            allowed_entry=ENTRY,
            source_ip=EGRESS,
            observe=self.hop_events.put,
        )
        self.stop_egress = self.stack.enter_context(ExitStack())
        self.stop_egress.enter_context(running(self.egress))
        self.entry = Relay(
            (CLIENT, 0),
            self.endpoint.server_address,
            egress=self.egress.server_address,
            source_ip=ENTRY,
            observe=self.hop_events.put,
        )
        self.stop_entry = self.stack.enter_context(ExitStack())
        self.stop_entry.enter_context(running(self.entry))

    def probe(self, endpoint, nonce):
        connection = HTTPConnection(*endpoint, timeout=2)
        with ExitStack() as stack:
            stack.callback(connection.close)
            connection.request("GET", "/probe?nonce=" + nonce)
            response = connection.getresponse()
            self.assertEqual(response.status, 200)
            return json.loads(response.read())

    def assert_healthy_direct_control(self):
        nonce = uuid4().hex
        self.assertEqual(
            self.probe(self.endpoint.server_address, nonce), {"nonce": nonce, "sourceIp": CLIENT}
        )
        observed_nonce, observed_peer = self.endpoint_events.get(timeout=2)
        self.assertEqual(observed_nonce, nonce)
        self.assertEqual(observed_peer[0], CLIENT)
        self.assertEqual(self.endpoint_connections.get(timeout=2), observed_peer)
        self.assertTrue(self.endpoint_events.empty())
        self.assertTrue(self.endpoint_connections.empty())

    def assert_broken_probe(self, stream):
        nonce = uuid4().hex
        try:
            stream.sendall(
                ("GET /probe?nonce=" + nonce + " HTTP/1.1\r\nHost: owned.invalid\r\n\r\n").encode("ascii")
            )
            with HTTPResponse(stream) as response:
                response.begin()
                self.fail("probe returned HTTP status " + str(response.status))
        except (HTTPException, OSError):
            pass

    def test_hops_and_endpoint_correlate(self):
        nonce = uuid4().hex
        self.assertEqual(
            self.probe(self.entry.server_address, nonce), {"nonce": nonce, "sourceIp": EGRESS}
        )
        events = [self.hop_events.get(timeout=2), self.hop_events.get(timeout=2)]
        by_role = {event.hop: event for event in events}
        first = by_role["entry"]
        second = by_role["egress"]
        observed_nonce, observed_peer = self.endpoint_events.get(timeout=2)
        self.assertEqual(observed_nonce, nonce)
        self.assertEqual(first.inbound_local, self.entry.server_address)
        self.assertEqual(first.outbound_local, second.inbound_peer)
        self.assertEqual(first.outbound_peer, second.inbound_local)
        self.assertEqual(second.outbound_local, observed_peer)
        self.assertEqual(second.outbound_peer, self.endpoint.server_address)
        self.assertEqual(self.endpoint_connections.get(timeout=2), observed_peer)
        self.assertTrue(self.endpoint_events.empty())

    def test_entry_outage_disconnects_existing_and_blocks_new(self):
        self.assert_outage(self.stop_entry)

    def test_egress_outage_disconnects_existing_and_blocks_new(self):
        self.assert_outage(self.stop_egress)

    def assert_outage(self, hop):
        with socket.create_connection(self.entry.server_address, timeout=2) as stream:
            reached = {self.hop_events.get(timeout=2).hop, self.hop_events.get(timeout=2).hop}
            self.assertEqual(reached, {"entry", "egress"})
            self.assertEqual(self.endpoint_connections.get(timeout=2)[0], EGRESS)
            hop.close()
            self.assert_broken_probe(stream)
        try:
            with socket.create_connection(self.entry.server_address, timeout=2) as new_stream:
                self.assert_broken_probe(new_stream)
        except OSError:
            pass
        self.assertTrue(self.endpoint_events.empty())
        self.assertTrue(self.endpoint_connections.empty())
        self.assert_healthy_direct_control()

    def test_egress_rejects_alternate_target(self):
        with ProbeServer((CLIENT, 0)) as alternate:
            with socket.create_connection(
                self.egress.server_address, timeout=2, source_address=(ENTRY, 0)
            ) as client:
                with self.assertRaises(OSError):
                    request_socks_connection(client, alternate.server_address)
        self.assertTrue(self.hop_events.empty())
        self.assertTrue(self.endpoint_events.empty())

    def test_egress_rejects_domain_ipv6_and_udp_requests(self):
        requests = {
            "domain": bytes((5, 1, 0, 3)),
            "IPv6": bytes((5, 1, 0, 4)),
            "UDP ASSOCIATE": bytes((5, 3, 0, 1)),
        }
        for label, request in requests.items():
            with self.subTest(label=label), socket.create_connection(
                self.egress.server_address, timeout=2, source_address=(ENTRY, 0)
            ) as client:
                client.sendall(bytes((5, 1, 0)))
                self.assertEqual(read_exact(client, 2), bytes((5, 0)))
                client.sendall(request)
                self.assertEqual(read_exact(client, len(FAILURE)), FAILURE)
        self.assertTrue(self.hop_events.empty())
        self.assertTrue(self.endpoint_connections.empty())

    def test_egress_rejects_unapproved_source(self):
        with socket.create_connection(self.egress.server_address, timeout=2) as client:
            with self.assertRaises((OSError, EOFError)):
                request_socks_connection(client, self.endpoint.server_address)
        self.assertTrue(self.hop_events.empty())
        self.assertTrue(self.endpoint_events.empty())


class ProbeTlsTest(unittest.TestCase):
    @unittest.skipUnless(
        os.environ.get("FINGERPRINT_PHONE_TEST_OPENSSL"),
        "set FINGERPRINT_PHONE_TEST_OPENSSL to opt into a temporary local TLS test",
    )
    def test_tls_probe_survives_incomplete_concurrent_handshake(self):
        cache = Path(__file__).resolve().parents[1] / ".local"
        cache.mkdir(exist_ok=True)
        with TemporaryDirectory(prefix="lab-tls-", dir=cache) as scratch, ExitStack() as stack:
            cert = Path(scratch) / "cert.pem"
            key = Path(scratch) / "key.pem"
            hostname = "probe.example.invalid"
            subprocess.run(
                [
                    os.environ["FINGERPRINT_PHONE_TEST_OPENSSL"],
                    "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                    "-subj", "/CN=" + hostname,
                    "-addext", "subjectAltName=DNS:" + hostname,
                    "-keyout", str(key), "-out", str(cert),
                ],
                check=True, capture_output=True, timeout=15,
            )
            endpoint = stack.enter_context(ProbeServer(
                (CLIENT, 0), certificate=cert, key=key
            ))
            thread = Thread(target=endpoint.serve_forever, kwargs={"poll_interval": 0.05})
            thread.start()
            stack.callback(thread.join)
            stack.callback(endpoint.shutdown)
            # An accepted socket that has not sent ClientHello must not block a valid probe.
            stack.enter_context(socket.create_connection(endpoint.server_address, timeout=2))
            egress = stack.enter_context(running(Relay(
                (CLIENT, 0), endpoint.server_address,
                allowed_entry=ENTRY, source_ip=EGRESS,
            )))
            entry = stack.enter_context(running(Relay(
                (CLIENT, 0), endpoint.server_address, egress=egress.server_address, source_ip=ENTRY,
            )))

            trust = ssl.create_default_context(cafile=str(cert))
            nonce = uuid4().hex
            with socket.create_connection(entry.server_address, timeout=2) as raw:
                with trust.wrap_socket(raw, server_hostname=hostname) as secure:
                    request = "GET /probe?nonce=" + nonce + " HTTP/1.1\r\nHost: " + hostname + "\r\n\r\n"
                    secure.sendall(request.encode("ascii"))
                    with HTTPResponse(secure) as response:
                        response.begin()
                        self.assertEqual(response.status, 200)
                        self.assertEqual(
                            json.loads(response.read()), {"nonce": nonce, "sourceIp": EGRESS}
                        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
