import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";

const java = readFileSync(new URL(
  "../../app/src/main/java/org/fingerprintphone/mvp/LocalWebRtcProbe.java", import.meta.url,
), "utf8");
const script = java.match(/<script nonce="[^"]+">([\s\S]+?)<\/script>/)?.[1];
assert.ok(script, "The test executes the app's embedded script");

const ipv4 = {
  candidate: "candidate:1 1 UDP 1 192.0.2.99 1234 typ host",
  type: "host",
  address: "192.0.2.99",
};
const ipv6 = {
  candidate: "candidate:2 1 UDP 1 2001:db8::8 1234 typ host",
  type: "host",
  address: "2001:db8::8",
};
const mdns = { candidate: "candidate:3 1 udp 1 Dqz-Test.local 1234 typ host" };
const unknownHost = { candidate: "candidate:4 1 UDP 1 unknown 1234 typ host", type: "host" };
const otherType = { candidate: "candidate:5 1 UDP 1 203.0.113.7 1234 typ srflx", type: "srflx" };

async function execute({
  candidates = [], secure = true, available = true, finish = true, failingOffer = false,
} = {}) {
  let timer;
  let closed = false;
  class PeerConnection {
    constructor(options) {
      assert.equal(options.iceServers.length, 0);
    }
    createDataChannel() {}
    createOffer() {
      return failingOffer ? Promise.reject(new Error("synthetic marker")) : Promise.resolve({});
    }
    async setLocalDescription() {
      for (const candidate of candidates) this.onicecandidate?.({ candidate });
      if (finish) this.onicecandidate?.({ candidate: null });
    }
    close() {
      closed = true;
    }
  }
  const window = { isSecureContext: secure };
  if (available) window.RTCPeerConnection = PeerConnection;
  runInNewContext(script, {
    window,
    setTimeout(callback) { timer = callback; },
    clearTimeout() { timer = undefined; },
  }, { timeout: 1_000 });
  await new Promise(resolve => setImmediate(resolve));
  timer?.();
  const encoded = JSON.stringify(window.__dzqRtcSummary);
  assert.ok(!encoded.includes("192.0.2.") && !encoded.includes("2001:db8")
    && !encoded.includes("Dqz-Test") && !encoded.includes("synthetic marker"));
  if (secure && available) assert.ok(closed, "The peer connection was closed");
  return JSON.parse(encoded);
}

assert.deepEqual(await execute({ candidates: [mdns, ipv4, ipv6, unknownHost, otherType] }),
  ["complete", 1, 1, 1, 1, 1]);
assert.deepEqual(await execute(), ["complete", 0, 0, 0, 0, 0]);
assert.deepEqual(await execute({ candidates: [ipv4], finish: false }), ["timeout", 0, 1, 0, 0, 0]);
assert.deepEqual(await execute({ candidates: Array(129).fill(ipv4) }), ["limit", 0, 128, 0, 0, 0]);
assert.deepEqual(await execute({ available: false }), ["unavailable", 0, 0, 0, 0, 0]);
assert.deepEqual(await execute({ secure: false }), ["unavailable", 0, 0, 0, 0, 0]);
assert.deepEqual(await execute({ failingOffer: true }), ["error", 0, 0, 0, 0, 0]);
console.log("PASS: candidate classes, no raw output, empty ICE servers, zero result, partial timeout, "
  + "sampling bound, unavailable and error states.");
