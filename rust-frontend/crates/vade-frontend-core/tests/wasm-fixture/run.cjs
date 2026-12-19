// Node simulates normal browser JavaScript APIs and an isolated pinned Core wire fixture.
// No TLS controls, real browser cookies, credentials, network or production Core are used.
const assert = require("node:assert/strict");
const modulePath = process.argv[2];
if (!modulePath) throw new Error("Pass wasm-bindgen's --target nodejs output .js path");
const calls = {http: [], ws: [], pairings: 0};
const origins = new URL("http://127.0.0.1:17767");
let cookie = "";
let latestSocket;
const closeFrames = [];
let closedFixture = false, closeNumber = 0;
global.queueFixtureCloseable = () => {
  latestSocket.frame({jsonrpc:"2.0",method:"event",params:{session_id:"closeable",seq:51,type:"queue.updated",payload:{
    session_id:"closeable",running:null,running_state:null,pending:[{turn_id:"queued-close",state:"queued"}]}}});
};
global.showFixtureStopTurn = () => {
  const e = (seq,type,payload,owner="one") => latestSocket.frame({jsonrpc:"2.0",method:"event",params:{session_id:owner,seq,type,payload}});
  e(8,"turn.approval_resolved",{turn_id:"t",request_id:"p",decision:"deny",state:"running"});
  e(9,"turn.started",{turn_id:"foreign",state:"running"},"other");
  e(10,"queue.updated",{session_id:"one",running:null,running_state:null,pending:[{turn_id:"queued",state:"queued"}]});
  e(11,"turn.started",{turn_id:"running-a", state:"running"});
}
global.finishFixtureStopTurn = () => {
  const e = (seq,type,payload) => latestSocket.frame({jsonrpc:"2.0",method:"event",params:{session_id:"one",seq,type,payload}});
  e(12,"turn.interrupted",{turn_id:"running-a",state:"interrupted"});
  e(13,"turn.started",{turn_id:"running-b",state:"running"});
};
const queueCancelFrames = [];
const queueRows = (...ids) => ids.map(turn_id=>({turn_id,state:"queued",client_msg_id:null,enqueued_at:1}));
const queueEvent = (seq,type,payload,owner="one") => latestSocket.frame({jsonrpc:"2.0",method:"event",
  params:{session_id:owner,seq,type,payload}});
global.showFixtureQueue = () => {
  queueEvent(14,"queue.updated",{session_id:"one",running:"running-b",pending:queueRows("queue-a","queue-b")});
  queueEvent(200,"queue.updated",{session_id:"other",running:null,pending:queueRows("foreign")},"other");
};
global.dequeueFixtureA = () => {
  queueEvent(15,"turn.started",{turn_id:"queue-a",state:"running"});
  queueEvent(14,"queue.updated",{session_id:"one",running:null,pending:queueRows("queue-a","queue-b")});
};
global.finishFixtureQueueCancel = () => {
  queueEvent(16,"turn.cancelled",{turn_id:"queue-b",state:"cancelled"});
  queueEvent(17,"queue.updated",{session_id:"one",running:"queue-a",pending:queueRows("race-running","uncertain")});
};
let holdNextTask = false, releaseHeldTask, hidePage = false;
global.hideFixturePage = () => { hidePage = true; };
global.holdNextFixtureTaskRead = () => { holdNextTask = true; };
global.releaseHeldFixtureTaskRead = () => { assert.equal(typeof releaseHeldTask, "function"); releaseHeldTask(); releaseHeldTask=undefined; };
let proof = "", modelOverride = null, modelUnavailable = false, badModelReceipt = false;
const modelFrames = [];
global.modelUnavailableOnNextCatalog = () => { modelUnavailable = true; };
global.corruptNextModelReceipt = () => { badModelReceipt = true; };
let badGroupReceipt = false;
global.corruptNextGroupReceipt = () => { badGroupReceipt = true; };
const createdGroupId = "11111111111141118111111111111111";
const allGroups = [{group_id:"group-one",name:"项目",session_count:1, sort_order:0,created_at:1,icon:null,color:null}];
const groupFrames = [];
const groupReceipt = ({session_count, ...row}) => row;
const fixtureModel = (id, available) => ({id, provider:"sample", display_name:id.split("/")[1],
  input_modalities:["text"], max_image_bytes:null, max_image_px:null, max_images_per_turn:null,
  context_window:null, supports_tools:null, priority:0, available});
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
    assert.equal(url.origin, this.location.origin);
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
    latestSocket=this;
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
    } else if (req.method === "task/list") {
      if (req.params.states || req.params.kinds) {
        if (req.params.cursor===undefined) {
          assert.deepEqual(req.params,{limit:50,states:["failed"],kinds:["subagent"]});
          queueMicrotask(()=>response({tasks:[{task_id:"failed-job",session_id:"one",name:"Scoped",
            state:"failed",kind:"subagent",started_at:1000,ended_at:3000,duration_ms:2000,summary:"Fixture"}],next_cursor:"filtered-next"}));
        } else {
          assert.deepEqual(req.params,{limit:50,cursor:"filtered-next",states:["failed"],kinds:["subagent"]});
          queueMicrotask(()=>response({tasks:[],next_cursor:null}));
        }
      } else if (holdNextTask) {
        holdNextTask = false;
        assert.deepEqual(req.params,{limit:50});
        releaseHeldTask = () => response({tasks:[],next_cursor:null});
      } else if (req.params.cursor === undefined) {
        assert.deepEqual(req.params,{limit:50});
        queueMicrotask(()=>response({tasks:[{task_id:"task-1",session_id:"one",state:"waiting_approval",name:"Sample",summary:"Read only"}],next_cursor:"opaque-next"}));
      } else {
        assert.deepEqual(req.params,{limit:50,cursor:"opaque-next"});
        queueMicrotask(()=>response({tasks:[],next_cursor:null}));
      }
    } else if (req.method === "ui/modules") {
      assert.deepEqual(req.params,{});
      queueMicrotask(()=>response({revision:3,modules:[
        {module_id:"sample",instance_id:"a",display_name:"Test",online:false,version:"1",pages:[{id:"info",title:"Info",version:1,requires:[]}]},
        {module_id:"sample",instance_id:"b",display_name:"Test",online:true,version:"1",pages:hidePage ? [] : [
          {id:"read",title:"Read",version:1,requires:[]},{id:"scoped",title:"Scoped",version:1,requires:["session"]}]}
      ]}));
    } else if (req.method === "ui/page.get") {
      assert.deepEqual(req.params,{module_id:"sample",instance_id:"b",page_id:"read"});
      queueMicrotask(()=>response({sha256:"1".repeat(64),schema:{type:"column",children:[
        {type:"text",props:{text:"Visible text"}},{type:"text",data_ref:"page.state.count"},{type:"component",component:"Button",on:{click:{kind:"tools/call"}}}
      ]}}));
    } else if (req.method === "ui/state.get") {
      assert.deepEqual(req.params,{module_id:"sample",instance_id:"b",page_id:"read"});
      queueMicrotask(()=>response({rev:1,state:{count:42,not_requested:"do not project"}}));
    } else if (req.method === "session/group.list") {
      assert.deepEqual(req.params, {});
      groupFrames.push("list");
      queueMicrotask(() => response({groups:allGroups}));
    } else if (req.method === "session/group.create") {
      assert.deepEqual(req.params, {name:"设计组",csrf:proof});
      groupFrames.push("create");
      const row={group_id:createdGroupId,name:req.params.name,session_count:0, sort_order:0,created_at:2,icon:null,color:null};
      allGroups.push(row);
      queueMicrotask(() => response({group: groupReceipt(row)}));
    } else if (req.method === "session/group.update") {
      assert.deepEqual(req.params, {group_id:createdGroupId,name:badGroupReceipt ? "待核对" : "发布组",csrf:proof});
      groupFrames.push("update");
      const row=allGroups[1]; row.name=req.params.name;
      const receipt=groupReceipt(row);
      if(badGroupReceipt) receipt.group_id="group-one";
      badGroupReceipt=false;
      queueMicrotask(() => response({group:receipt}));
    } else if (req.method === "session/search") {
      assert.deepEqual(req.params, {query:"测试",offset:0,limit:20});
      queueMicrotask(() => response({results:[{session_id:"one",title:"结果",matched_in:"body",snippet:"测试",
        message_id:"m",snippet_offset:0,updated_at:1,archived:false}],total:1}));
    } else if (req.method === "session/rename") {
      assert.deepEqual(req.params,{session_id:"one",title:"重命名",csrf:proof});
      queueMicrotask(() => response({ok:true,session:{session_id:"one",title:"重命名"}}));
    } else if (req.method === "session/pin") {
      assert.deepEqual(req.params,{session_id:"one",pinned:true,csrf:proof});
      queueMicrotask(() => response({ok:true,pinned_at:Date.now()}));
    } else if (req.method === "session/archive") {
      assert.deepEqual(req.params,{session_id:"one",archived:false,csrf:proof});
      queueMicrotask(() => response({ok:true,archived_at:null}));
    } else if (req.method === "session/group.assign") {
      const correct = calls.ws.filter(v=>v==="session/group.assign").length === 1 ? "group-one" : null;
      assert.deepEqual(req.params,{session_id:"one",group_id:correct,csrf:proof});
      queueMicrotask(() => response({ok:true,group_id:correct}));
    } else if (req.method === "model/list") {
      assert.deepEqual(req.params, {});
      modelFrames.push("catalog");
      const secondAvailable = !modelUnavailable;
      modelUnavailable = false;
      queueMicrotask(() => response({revision:4,not_modified:false,models:[
        fixtureModel("sample/default",true), fixtureModel("sample/second",secondAvailable), fixtureModel("sample/offline",false)
      ],default:{model_id:"sample/default",source:"global",resolved:true}}));
    } else if (req.method === "session/model.set") {
      const expected = modelFrames.filter(v => v === "set").length === 1 ? null : "sample/second";
      assert.deepEqual(req.params, {session_id:"one",model_id:expected,csrf:proof});
      modelFrames.push("set");
      modelOverride = expected;
      const effective_at = badModelReceipt ? "now" : "next_turn";
      badModelReceipt = false;
      queueMicrotask(() => response({model_id:modelOverride || "sample/default",source:modelOverride ? "session" : "global", effective_at}));
    } else if (req.method === "session/model.get") {
      const id = req.params.session_id;
      assert.ok(["one","readonly"].includes(id));
      assert.deepEqual(req.params,{session_id:id});
      modelFrames.push(id === "one" ? "verify" : "readonly");
      const chosen = id === "one" ? modelOverride : null;
      queueMicrotask(() => response({model_id:chosen || "sample/default",source:chosen ? "session" : "global",resolved:true}));
    } else if (req.method === "ui/detach") {
      const expected = ["one","readonly","closeable"][calls.ws.filter(v=>v==="ui/detach").length-1];
      assert.deepEqual(req.params,{session_id:expected});
      assert.equal(req.id,undefined);
    } else if (req.method === "session/close") {
      const owner=req.params.session_id;
      assert.deepEqual(req.params,{session_id:owner,csrf:proof});
      closeFrames.push("write:"+owner);
      if(owner==="close-not-sure") {
        queueMicrotask(()=>response({ok:true,state:"open"}));
      } else {
        assert.equal(owner,"closeable");
        if(++closeNumber===1) {
          queueMicrotask(()=>this.frame({jsonrpc:"2.0",id:req.id,error:{code:"INVALID_ARGUMENT",data:{reason:"turn_active"}}}));
        } else {
          closedFixture=true;
          queueMicrotask(()=>{
            this.frame({jsonrpc:"2.0",method:"event",params:{session_id:owner,seq:52,type:"session.updated",
              payload:{session_id:owner,state:"closed"}}});
            response({ok:true,state:"closed"});
          });
        }
      }
    } else if (req.method === "ui/attach") {
      if(["closeable","close-not-sure"].includes(req.params.session_id)) {
        const owner=req.params.session_id;
        const closed=owner==="closeable" && closedFixture;
        const cursor=closed ? 52 : 50;
        closeFrames.push("read:"+owner+":"+(closed?"closed":"open"));
        assert.deepEqual(req.params,{session_id:owner,text_outbox_v1:true});
        queueMicrotask(()=>response({session_id:owner,from_seq:cursor,text_outbox_v1:!closed,
          snapshot:{from_seq:cursor,session:{id:owner,state:closed?"closed":"open"},turns:[],
            queue:{running:null,pending:[]},pending_truncated:false,pending_inputs:[],pending_approvals:[],
            messages:[{id:"close-message",session_id:owner,role:"assistant",content:"close history"}]}}));
        return;
      }
      if(req.params.session_id === "readonly") {
        assert.deepEqual(req.params,{session_id:"readonly",text_outbox_v1:true});
        queueMicrotask(() => response({session_id:"readonly",from_seq:0,text_outbox_v1:false,
          snapshot:{from_seq:0,session:{id:"readonly",state:"open"},queue:{running:null,pending:queueRows("readonly-pending")},turns:[],messages:[
            {id:"existing",session_id:"readonly",role:"user",parts:[
              {type:"text",text:"before"},
              {type:"image",file_id:"blb_0123456789abcdefghijklmnop",mime:"image/png",
                name:"<literal>.png",size:1536,url:"https://never-fetched.invalid/history"},
              {type:"text",text:"after"}]},
            {id:"other",session_id:"foreign",role:"assistant",content:"not visible"}
          ]}}));
        return;
      }
      assert.deepEqual(req.params, {session_id: "one", text_outbox_v1: true});
      queueMicrotask(() => {
        this.event(6, {turn_id: "t", kind: "text", text: "pre"});
        response({session_id: "one", from_seq: 5, text_outbox_v1: true, snapshot: {from_seq: 5,
          session: {id: "one", state: "open"}, queue:{running:null,pending:queueRows("lease-only")}, turns: [], pending_approvals: [
            {session_id: "one", request_id: "p", turn_id: "t", expires_at: Date.now() + 60_000,
              tool: "fixture", args: {redacted: "not projected"}}
          ], messages: [{id: "m", session_id: "one", role: "assistant", content: "fixture"},
            {id: "other", session_id: "other", role: "assistant", content: "wrong"}]}});
        this.event(7, {turn_id: "t", kind: "text", text: "wrong"}, "other");
        this.event(7, {turn_id: "t", kind: "text", text: "post"});
      });
    } else if (req.method === "ui/queue.cancel") {
      const exact = ["queue-b","race-running","uncertain"][queueCancelFrames.length];
      assert.deepEqual(req.params,{session_id:"one",turn_id:exact,csrf:proof});
      queueCancelFrames.push(exact);
      if (exact === "race-running") {
        queueMicrotask(()=>this.frame({jsonrpc:"2.0",id:req.id,error:{code:"INVALID_ARGUMENT",message:"Turn is no longer queued"}}));
      } else {
        queueMicrotask(()=>response({ok:exact==="queue-b"}));
      }
    } else if (req.method === "ui/interrupt") {
      assert.deepEqual(req.params,{session_id:"one",turn_id:"running-a",csrf:proof});
      queueMicrotask(()=>response({ok:true}));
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
  assert.equal(calls.ws.filter(method => method === "ui/interrupt").length, 1);
  assert.equal(calls.ws.includes("task/log_tail"), false);
  assert.deepEqual(queueCancelFrames, ["queue-b","race-running","uncertain"]);
  for (const method of ["session/rename", "session/pin", "session/archive"]) {
    assert.equal(calls.ws.filter(wire => wire === method).length, 1);
  }
  assert.equal(calls.ws.filter(method => method === "session/group.assign").length, 2);
  assert.deepEqual(groupFrames, ["list","list","list","create","list","list","list","update","list","list","list","update","list"]);
  assert.equal(calls.ws.includes("session/group.delete"), false);
  assert.equal(calls.ws.some(method => method === "approval/decide"), false);
  assert.equal(calls.ws.filter(method => method === "ui/page.get").length, 1);
  assert.equal(calls.ws.filter(method => method === "ui/state.get").length, 1);
  assert.equal(calls.ws.includes("ui/tool.call"), false);
  assert.deepEqual(modelFrames, ["catalog","catalog","catalog","set","verify","set","verify","catalog","set","readonly"]);
  assert.equal(calls.ws.includes("model/discover"), false);
  assert.deepEqual(closeFrames, ["read:closeable:open","read:closeable:open","write:closeable","read:closeable:open",
    "write:closeable","read:closeable:closed","read:close-not-sure:open","write:close-not-sure","read:close-not-sure:open"]);

  console.log("PASS: actual Rust Wasm through deterministic browser/API fixture, not a real Core or browser profile");
}).catch(error => { console.error(error); process.exitCode = 1; });
