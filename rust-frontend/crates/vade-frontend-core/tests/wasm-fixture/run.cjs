// Node simulates normal browser JavaScript APIs and an isolated pinned Core wire fixture.
// No TLS controls, real browser cookies, credentials, network or production Core are used.
const assert = require("node:assert/strict");
const modulePath = process.argv[2];
if (!modulePath) throw new Error("Pass wasm-bindgen's --target nodejs output .js path");
const calls = {http: [], ws: [], pairings: 0};
const origins = new URL("http://127.0.0.1:17767");
let cookie = "";
let proof = "";
global.HTMLDocument = class {
  get cookie() { return cookie; }
};
global.Window = class {
  location = origins;
  isSecureContext = true;
  top = this;
  document = new global.HTMLDocument();
  privateTimers = new Map();
  nextTimer = 0;
  setTimeout(callback, ms) {
    const id = ++this.nextTimer;
    this.privateTimers.set(id, setTimeout(callback, ms));
    return id;
  }
  clearTimeout(id) { clearTimeout(this.privateTimers.get(id)); this.privateTimers.delete(id); }
  setInterval(callback, ms) {
    const id = ++this.nextTimer;
    this.privateTimers.set(id, setInterval(callback, ms));
    return id;
  }
  clearInterval(id) { clearInterval(this.privateTimers.get(id)); this.privateTimers.delete(id); }
  async fetch(req) {
    const url = new URL(req.url);
    assert.equal(url.origin, origins.origin);
    calls.http.push([req.method, url.pathname]);
    assert.equal(req.mode, "same-origin");
    assert.equal(req.redirect, "error");
    assert.equal(req.headers.has("origin"), false);
    assert.equal(req.headers.has("x-vade-session-token"), false);
    if (req.method === "GET" && url.pathname === "/healthz") {
      assert.equal(req.credentials, "omit");
      return Response.json({ok: true, version: "0.2.0-beta.1", policy_mode: "ask"});
    }
    assert.equal(url.pathname, "/ui/session");
    assert.equal(req.credentials, "same-origin");
    if (req.method === "POST") {
      const value = await req.json();
      const expected = ++calls.pairings === 1 ? "fixture-once" : "fixture-fresh";
      assert.equal(value.pair_code, expected);
      proof = "fixture-proof-with-token-" + calls.pairings;
      cookie = "__Host-ac_csrf=" + proof;
      return Response.json({device_id: "ui-1234567890abcdee"});
    }
    assert.equal(req.method, "DELETE");
    assert.equal(req.headers.get("x-vade-csrf"), proof);
    cookie = "";
    return new Response(null, {status: 204});
  }
};
global.WebSocket = class {
  readyState = 0;
  bufferedAmount = 0;
  constructor(url) {
    assert.equal(url, "wss://core-fixture.test/ws");
    queueMicrotask(() => { this.readyState = 1; this.onopen?.({}); });
  }
  close() {
    if (this.readyState >= 2) return;
    this.readyState = 3;
    this.onclose?.({});
  }
  frame(frame) {
    this.onmessage?.({data: new TextEncoder().encode(JSON.stringify(frame)).buffer});
  }
  event(seq, payload, owner = "one") {
    this.frame({jsonrpc: "2.0", method: "event", params: {session_id: owner, seq, type: "turn.delta", payload}});
  }
  send(text) {
    assert.equal(this.readyState, 1);
    const req = JSON.parse(text);
    calls.ws.push(req.method);
    const response = result => this.frame({jsonrpc: "2.0", id: req.id, result});
    if (req.method === "session/list") {
      queueMicrotask(() => response({sessions: [{session_id: "one", title: "core fixture", updated_at: 1,
        archived_at: null, pinned_at: null, unread: 0, state: "open"}], next_cursor: null}));
    } else if (req.method === "ui/attach") {
      assert.deepEqual(req.params, {session_id: "one", text_outbox_v1: true});
      queueMicrotask(() => {
        this.event(6, {turn_id: "t", kind: "text", text: "pre"});
        response({session_id: "one", from_seq: 5, text_outbox_v1: true, snapshot: {from_seq: 5,
          session: {id: "one", state: "open"}, turns: [], pending_approvals: [
            {session_id: "one", request_id: "p", turn_id: "t", expires_at: Date.now() + 60_000,
              tool: "fixture", args: {redacted: "not projected"}}
          ], messages: [{id: "m", session_id: "one", role: "assistant", content: "fixture"},
            {id: "other", session_id: "other", role: "assistant", content: "wrong"}]}});
        this.event(7, {turn_id: "t", kind: "text", text: "wrong"}, "other");
        this.event(7, {turn_id: "t", kind: "text", text: "post"});
      });
    } else if (req.method === "ui/submit") {
      assert.deepEqual(req.params, {client_msg_id: "once", content: [{text: "真实测试", type: "text"}],
        csrf: proof, session_id: "one", text_outbox_v1: true});
      queueMicrotask(() => response({turn_id: "sent", queue_pos: 1}));
    } else throw new Error("Unexpected wire method " + req.method);
  }
};
global.rotateFixtureBrowserCookie = () => { cookie = "__Host-ac_csrf=other-tab-lease-456789"; };
global.window = global.self = new global.Window();
const fixture = require(modulePath);
assert.ok(fixture.http_preview_is_unavailable());
assert.equal(calls.http.length, 0);
global.window.location = new URL("https://core-fixture.test");
fixture.run_fixture().then(() => {
  assert.equal(calls.http.filter(([method]) => method === "DELETE").length, 1);
  assert.equal(calls.ws.filter(method => method === "ui/submit").length, 1);
  assert.equal(calls.ws.some(method => method === "approval/decide"), false);
  console.log("PASS: actual Rust Wasm through deterministic browser/API fixture, not a real Core or browser profile");
}).catch(error => { console.error(error); process.exitCode = 1; });
