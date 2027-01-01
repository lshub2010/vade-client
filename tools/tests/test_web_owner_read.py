"""Offline tests of the exact Wasm JS interop; full Core/UI acceptance is separate."""

from pathlib import Path
import re
import shutil
import subprocess
import unittest


UI = Path(__file__).resolve().parents[2] / (
    "composeApp/src/wasmJsMain/kotlin/vade/ui/BrowserStoredImages.kt"
)
JS = r"""
const assert = require('node:assert/strict');
const vm = require('node:vm');
const origin = 'https://localhost';
const path = origin + '/ui/blob/read';
const file = 'blb_' + 'a'.repeat(26);
const mime = 'image/png';
const tag = '"sha256:' + 'a'.repeat(64) + '"';
function env(get, extra = {}) {
    return vm.createContext({
        location: {protocol:'https:', origin},
        AbortController, Uint8Array, Blob, fetch:get,
        ...extra
    });
}
async function capability(status, marker) {
    let called = 0;
    const browser = env(async (url, options) => {
        called++;
        assert.equal(url,path);
        assert.equal(options.method,'OPTIONS');
        assert.equal(options.credentials,'omit');
        assert.equal(options.redirect,'error');
        assert.equal(options.mode,'same-origin');
        assert.equal(options.referrerPolicy,'strict-origin');
        assert.equal(options.headers,undefined);
        return {status,url,redirected:false,headers:new Headers({'x-vade-blob-read':marker})};
    });
    const probe = vm.runInContext('(' + probes[0] + ')', browser);
    const supported = await new Promise(done => probe(origin, done));
    assert.equal(called,1);
    return supported;
}
async function run({headers={}, code=200, chunks=[new Uint8Array([1,2])],
                    current=()=>true, result=true, receives=1, stream=true}={}) {
    let calls = 0;
    let readers = 0;
    let failCount = 0;
    const browser = env(async (url, options) => {
        calls++;
        assert.equal(url,path);
        assert.equal(options.method,'POST');
        assert.equal(options.credentials,'same-origin');
        assert.equal(options.redirect,'error');
        assert.equal(options.cache,'no-store');
        assert.equal(options.referrerPolicy,'strict-origin');
        assert.equal(options.headers['x-vade-csrf'],'synthetic-only');
        assert.deepEqual(JSON.parse(options.body),{file_id:file,variant:'stored'});
        let i = 0;
        return {url,redirected:false,status:code,
            headers:new Headers({
                'x-vade-blob-read':'owner-post-v1', 'x-vade-file-id':file,
                'x-vade-blob-variant':'stored','x-content-type-options':'nosniff',
                'cache-control':'private, no-store','content-length':'2','content-type':mime,
                etag:tag, ...headers
            }),body:{getReader(){readers++; return {
                async read(){ return i < chunks.length ? {value:chunks[i++],done:false} : {done:true}; },
                releaseLock(){}
            };}}};
    });
    const fetch = vm.runInContext('(' + probes[1] + ')', browser);
    const value = await new Promise(done => fetch(origin,'synthetic-only',file,'stored',2,2,mime,current,
        (data,length,type,etag)=>done([Array.from(new Uint8Array(data)),length,type,etag]),
        ()=>{failCount++;done(null);}));
    assert.equal(calls,receives);
    if (result) assert.deepEqual(value,[[1,2],'2',mime,tag]);
    else {
        assert.equal(failCount,1);
        assert.equal(value,null);
    }
    assert.equal(readers,stream?1:0);
}
(async () => {
    assert.equal(await capability(204,'owner-post-v1'),true);
    assert.equal(await capability(204,'not-a-supported-scope'),false);
    assert.equal(await capability(200,'owner-post-v1'),false);
    await run();
    await run({chunks:[new Uint8Array([1]),new Uint8Array([2])]});
    await run({code:404,result:false,stream:false});
    for (const h of [
        {'x-vade-file-id':'unknown'}, {'x-vade-blob-read':'legacy'}, {'content-type':'text/html'},
        {'content-length':'9000000'}, {'content-length':'1'}, {etag:'W/'+tag},
        {'content-range':'bytes 0-1/2'}, {'cache-control':'private,max-age=600'},
        {'x-vade-blob-variant':'thumbnail'}, {'x-content-type-options':'unknown'},
    ]) await run({headers:h,result:false,stream:false});
    await run({chunks:[new Uint8Array([1])],result:false});
    await run({chunks:[new Uint8Array([1,2,3])],result:false});
    await run({current:()=>false,result:false,receives:0,stream:false});
    let checks=0;
    await run({current:()=>++checks < 4,result:false});
    console.log('PASS exact browser fetch boundary: discovery, current, length, identity and format');
})().catch(error => {console.error(error);process.exitCode=1});
"""


class BrowserOwnerTransportTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("node"), "Node is required for offline Wasm JS tests")
    def test_exact_embedded_fetch_boundary(self):
        import json
        text = UI.read_text(encoding="utf-8")
        probes = re.findall(r'@JsFun\("""(.*?)"""\)\s*private external fun (probeOwnerRead|fetchOwnedImage)\(', text, re.S)
        # Find each declaration and its immediately preceding annotation rather
        # than copying test implementations into the harness.
        self.assertEqual([name for _, name in probes], ["probeOwnerRead", "fetchOwnedImage"])
        value = "const probes = " + json.dumps([src for src,_ in probes]) + ";\n" + JS
        subprocess.run(["node","-"], input=value, text=True, check=True, timeout=20)


if __name__ == "__main__":
    unittest.main()
