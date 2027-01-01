"""Disposable native UI grant, real IK/session+policy; no external model or action."""
from contextlib import redirect_stdout
import asyncio
import base64
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import threading

import pytest
import uvicorn

root = Path(sys.argv[1]).resolve(strict=True)
sys.path[:0] = [str(root / "core"), str(root / "protocol/core/python"), str(root / "sdk/python")]
os.environ["NO_PROXY"] = os.environ["no_proxy"] = "127.0.0.1,localhost"
from tests.e2e.test_native_approval_ws import _demo, _serve
from vade.admin.cli import main

with tempfile.TemporaryDirectory() as directory, pytest.MonkeyPatch.context() as patch:
    uncaught = []
    original_hook = threading.excepthook
    def catch_thread_failure(args):
        uncaught.append(args.exc_type.__name__)
        original_hook(args)
    patch.setattr(threading, "excepthook", catch_thread_failure)
    # Observe the actual ASGI socket set too: Core removes its session from
    # its own map before the TLS close handshake finishes. Stopping uvicorn
    # in that gap sends a second close frame to a socket already closing.
    servers = []

    class ObservedServer(uvicorn.Server):
        async def serve(self, *args, **kwargs):
            servers.append(self)
            return await super().serve(*args, **kwargs)

    patch.setattr(uvicorn, "Server", ObservedServer)
    home = Path(directory)
    public = home / "client.pub"
    public.write_text(sys.argv[2] + "\n", encoding="ascii")
    with redirect_stdout(io.StringIO()) as cli:
        assert main(["trust-ui", "--data-dir", directory, "--pubkey-file", str(public)]) == 0
    assert json.loads(cli.getvalue())["device_id"].startswith("ui-")
    with _serve(home, patch) as (app, _, http_url, ws_url, tls):
        with _demo(app, ws_url, tls, home) as calls:
            cert = base64.b64encode((home / "tls/server.crt").read_bytes()).decode("ascii")
            print("READY", http_url.split(":")[-1], app.identity.public_key_hex, cert, flush=True)
            verify = sys.stdin.readline().strip() == "verify"
            if verify:
                # Exactly one approved turn and one approved page action; no stale/denied retries.
                assert len(calls) == 2, len(calls)
        # A daemon exception does not by itself set Python's exit status. Give the
        # real WSS peers time to detach before stopping uvicorn, then fail on any
        # uncaught worker error. An early stdin close is a failed run, never a pass.
        async def drain():
            (server,) = servers
            async with asyncio.timeout(8):
                while app._test_core_app._connections or server.server_state.connections:
                    await asyncio.sleep(0.02)

        asyncio.run_coroutine_threadsafe(drain(), app._test_data_loop).result(timeout=10)
    assert not uncaught, "native fixture worker failed: " + ", ".join(uncaught)
    assert verify, "client stopped before verification"
    print("VERIFIED", flush=True)
