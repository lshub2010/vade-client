"""Opt-in native admin -> packaged SDK test: true WSS, first enrollment, fresh IK, restart."""

import asyncio
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory


async def verify(data: Path) -> None:
    meta = json.loads(Path(os.environ["VADE_TEST_LOCAL_MODULE"]).read_text(encoding="utf-8"))
    if not re.fullmatch(r"wss://127\.0\.0\.1:[0-9]{1,5}/ws", meta["url"]):
        raise RuntimeError("this fixture accepts only a local listener")
    wheel = Path(os.environ["VADE_TEST_SDK_WHEEL"]).resolve(strict=True)
    root = Path(os.environ["VADE_TEST_ROOT"]).resolve(strict=True)
    if wheel.suffix != ".whl" or not wheel.name.startswith("vade_sdk-"):
        raise ValueError("provide the local Vade SDK test wheel")
    sys.path[:0] = [str(wheel), str(root / "protocol/core/python")]
    for name in ("CORE_PUBLIC_KEY", "CORE_NOISE_FINGERPRINT", "CORE_TLS_FINGERPRINT",
                 "CORE_FINGERPRINT", "VADE_PAIR_CODE", "VADE_CORE_URL"):
        os.environ.pop(name, None)
    os.environ.update(NO_PROXY="127.0.0.1,localhost", no_proxy="127.0.0.1,localhost",
                      VADE_DATA_DIR=str(data), MODULE_KEY_PATH=str(data / "module.key"),
                      CORE_TLS_CA_FILE=meta["ca"])
    import vade_sdk
    from vade_sdk import ModuleApp, ToolSpec
    from vade_sdk.transport import serve
    if not str(vade_sdk.__file__).startswith(str(wheel) + os.sep):
        raise RuntimeError("SDK did not load from the supplied wheel")

    page_only = os.environ.get("VADE_TEST_PAGE_ONLY") == "1"
    memory_only = os.environ.get("VADE_TEST_MEMORY_ONLY") == "1"
    if memory_only and page_only:
        raise RuntimeError("memory and page fixtures must be separate")

    def ping():
        if page_only:
            (state / "pinged").touch(exist_ok=False)
        return {"ready": True}

    kind = os.environ.get("VADE_TEST_PAGE_KIND")
    pages = []
    if page_only:
        if kind not in ("INLINE", "REFERENCE", "STATIC"):
            raise ValueError("unknown module page fixture")
        label = "Local module" if kind == "STATIC" else {"bind": "page.state.label"}
        tree = {"type": "column", "children": [
            {"type": "text", "props": {"text": label}},
            {"type": "component", "component": "Button", "props": {"text": "Ping", "style": "primary"},
             "on": {"click": {"kind": "tools/call", "tool": "ping", "args": {}}}},
        ]}
        schema = tree
        if kind == "REFERENCE":
            encoded = json.dumps(tree, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
            schema = {"ref": {"page_id": "overview", "sha256": hashlib.sha256(encoded).hexdigest()}}
        pages.append({"id": "overview", "title": "Overview", "icon": "list", "version": 1, "schema": schema})

    preview = os.environ.get("VADE_TEST_GOVERNANCE_V2") == "1"
    state = Path(os.environ["VADE_TEST_LOCAL_MODULE"]).parent

    async def register(code):
        provider = None
        if memory_only:
            from live_memory_provider import fixture
            module, provider = fixture(data)
        else:
            module = ModuleApp("com.example.handoff", "1.0.0", instance_id="handoff-1",
                               concurrency="pooled" if preview else "exclusive", ui_pages=pages)
            module.add_tool(ToolSpec("ping", ping, "Disposable loopback test"))
        if page_only and kind != "STATIC":
            def page_state(params):
                if params != {"page_id": "overview"}:
                    raise ValueError("unknown fixture page")
                return {"rev": 1, "state": {"label": "Local module"}}

            module.on_rpc("state/get", page_state)
            if kind == "REFERENCE":
                async def page_schema(params):
                    if params != {"page_id": "overview"}:
                        raise ValueError("unknown fixture page")
                    return {"schema": tree}

                module.on_rpc("page/get", page_schema)
        service = asyncio.create_task(serve(module, meta["url"], pair_code=code))
        try:
            for _ in range(800):
                if service.done() or module._transport is not None:
                    break
                await asyncio.sleep(.01)
            if service.done() or module._transport is None:
                raise RuntimeError("local module did not register")
            heartbeat = await module._transport.request("module/heartbeat", {"load": 0, "inflight": 0}, timeout=4)
            if heartbeat.get("ok") is not True:
                raise RuntimeError("local heartbeat not confirmed")
            if memory_only or ((preview or page_only) and code is None):
                # Only touch empty synchronization files in this fixture's temporary directory.
                (state / "registered").touch()
                for _ in range(1600 if memory_only else 400):
                    if (state / "finish").exists():
                        break
                    await asyncio.sleep(.05)
                else:
                    raise RuntimeError("client verification did not finish")
        finally:
            if module._stopped:
                module._stopped.set()
            try:
                if not service.done():
                    await asyncio.wait_for(service, timeout=5)
            finally:
                if provider is not None:
                    provider.close()

    await register(sys.stdin.buffer.readline().decode("utf-8").strip())
    if memory_only:
        return
    key = data / "module.key"
    pin = data / "core_pin.json"
    if not key.is_file() or not pin.is_file():
        raise RuntimeError("missing paired identity")
    before = key.read_bytes(), pin.read_bytes()
    await register(None)
    if before != (key.read_bytes(), pin.read_bytes()):
        raise RuntimeError("identity changed unexpectedly on normal reconnect")


if __name__ == "__main__":
    with TemporaryDirectory() as temp:
        asyncio.run(verify(Path(temp)))
