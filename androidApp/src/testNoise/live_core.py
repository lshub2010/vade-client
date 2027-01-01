"""Isolated loopback fixture for Android JVM tests. Never load a user Core config."""
import importlib.util
from pathlib import Path
import sys
import tempfile

root = Path(sys.argv[1])
sys.path[:0] = [str(root / 'core'), str(root / 'protocol/core/python')]
spec = importlib.util.spec_from_file_location("blob_e2e", root / "core/tests/e2e/test_blob_token_ws.py")
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)
with tempfile.TemporaryDirectory() as directory:
    core = fixture.live_core.__wrapped__(Path(directory))
    app, http_url, _, _ = next(core)
    try:
        key = bytes.fromhex(sys.argv[2])
        app.whitelist.add("com.example.android", "e2e", fixture._fp(key), public_key=key)
        app.loop.llm = fixture.MockLLMProvider([])
        print("READY", http_url.split(":")[-1], app.identity.public_key_hex, flush=True)
        sys.stdin.readline()
    finally:
        next(core, None)
