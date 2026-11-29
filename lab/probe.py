"""Owned probe endpoint. TLS uses a certificate and key supplied by the operator."""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import ssl
from urllib.parse import parse_qs, urlsplit

from relay import address

HANDSHAKE_TIMEOUT = 5

NONCE = re.compile(r"[A-Za-z0-9_-]{12,128}\Z")


class ProbeHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        request = urlsplit(self.path)
        params = parse_qs(request.query, keep_blank_values=True)
        values = params.get("nonce", [])
        if request.path != "/probe" or set(params) != {"nonce"}:
            self.send_error(404)
            return
        if len(values) != 1 or not NONCE.fullmatch(values[0]):
            self.send_error(400)
            return
        origin = self.client_address
        if self.server.observe:
            self.server.observe(values[0], origin)
        body = json.dumps({"nonce": values[0], "sourceIp": origin[0]}).encode("ascii")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True

    def log_message(self, *_):
        pass


class ProbeServer(ThreadingHTTPServer):
    def __init__(
        self, listen, *, observe=None, observe_connection=None, certificate=None, key=None
    ):
        self.observe = observe
        self.observe_connection = observe_connection
        self.context = None
        if certificate is not None:
            self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            self.context.minimum_version = ssl.TLSVersion.TLSv1_2
            self.context.load_cert_chain(certificate, key)
        super().__init__(listen, ProbeHandler)

    def get_request(self):
        stream, peer = super().get_request()
        try:
            stream.settimeout(HANDSHAKE_TIMEOUT)
            if self.context is not None:
                stream = self.context.wrap_socket(
                    stream, server_side=True, do_handshake_on_connect=False
                )
            if self.observe_connection:
                self.observe_connection(peer)
            return stream, peer
        except BaseException:
            stream.close()
            raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--listen", required=True, type=address)
    parser.add_argument("--certificate")
    parser.add_argument("--key")
    parser.add_argument("--allow-loopback-http", action="store_true")
    args = parser.parse_args()
    if bool(args.certificate) != bool(args.key):
        parser.error("supply both --certificate and --key")
    if not args.certificate and not (
        args.allow_loopback_http and args.listen[0].startswith("127.")
    ):
        parser.error("TLS certificates are required outside the loopback test")

    def observe(nonce, source):
        print(json.dumps({"nonce": nonce, "sourceIp": source[0], "sourcePort": source[1]}), flush=True)

    with ProbeServer(
        args.listen, observe=observe, certificate=args.certificate, key=args.key
    ) as server:
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
