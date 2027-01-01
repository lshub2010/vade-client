/* Node's JS VM executes the exact browser interop predicates from the Wasm
   entry using synthetic documents; no DOM, network or credential fixture. */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname,
  '../composeApp/src/wasmJsMain/kotlin/vade/ui/main.kt'), 'utf8');
function policy(functionName, inputs) {
  const declarations = source.matchAll(/@JsFun\((?:"""([\s\S]*?)"""|"([^"\n]*)")\)\s*private external fun (\w+)/g);
  const declaration = [...declarations].find(([, , , name]) => name === functionName);
  assert.ok(declaration, `Missing current entry predicate: ${functionName}`);
  const window = { isSecureContext: inputs.secure };
  window.top = inputs.top ? window : {};
  const location = { protocol: inputs.protocol, hostname: inputs.hostname };
  return vm.runInNewContext(`(${declaration[1] ?? declaration[2]})()`, { window, location });
}

for (const [headline, inputs, pair, preview] of [
  ['real top-level HTTPS', { top:true, secure:true, protocol:'https:', hostname:'core.example.invalid' }, true, true],
  ['embedded HTTPS', { top:false, secure:true, protocol:'https:', hostname:'core.example.invalid' }, false, false],
  ['insecure non-loopback', { top:true, secure:false, protocol:'http:', hostname:'core.example.invalid' }, false, false],
  ['potentially trustworthy loopback is still demo-only', { top:true, secure:true, protocol:'http:', hostname:'127.0.0.1' }, false, true],
  ['loopback frame', { top:false, secure:true, protocol:'http:', hostname:'localhost' }, false, false],
  ['IPv6 loopback accepted for demo', { top:true, secure:true, protocol:'http:', hostname:'[::1]' }, false, true],
  ['secure non-HTTP document', { top:true, secure:true, protocol:'file:', hostname:'' }, false, false],
  ['untrusted HTTPS document', { top:true, secure:false, protocol:'https:', hostname:'core.example.invalid' }, false, false],
]) {
  assert.equal(policy('canPairInThisWindow', inputs), pair, headline + ': pairing guard');
  assert.equal(policy('canPreviewInThisWindow', inputs), preview, headline + ': preview guard');
}
console.log('PASS: eight Miuix Web document cases from the actual JS interop; no Core traffic.');
