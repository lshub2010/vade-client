"""Loopback fixture only. Every key, account, cookie and TLS root is disposable."""

import asyncio
import base64
import datetime
import importlib.util
import ipaddress
import inspect
import json
import os
from types import SimpleNamespace
from pathlib import Path
import socket
import sys
from tempfile import TemporaryDirectory
import threading
import time

import uvicorn
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID


def get_only_hello(app):
    """Expose the C-17 contract, not Core's legacy POST compatibility route."""
    from starlette.datastructures import Headers
    from starlette.responses import JSONResponse

    async def checked(scope, receive, send):
        if scope["type"] == "http" and scope["path"] == "/admin/bind/info":
            headers = Headers(scope=scope)
            if (scope["method"] != "GET" or scope["query_string"]
                    or len(headers.getlist("x-bind-ticket")) != 1
                    or headers.get("content-length", "0") != "0"
                    or any(name in headers for name in ("content-type", "transfer-encoding", "authorization", "cookie"))):
                return await JSONResponse({"code": "INVALID_ARGUMENT"}, status_code=405,
                                          headers={"Allow": "GET", "X-Content-Type-Options": "nosniff"})(scope, receive, send)
        return await app(scope, receive, send)

    return checked


def serve(root: Path, directory: Path, data=None, *, data_loop=None):
    sys.path[:0] = [str(root / "core"), str(root / "protocol/core/python")]
    spec = importlib.util.spec_from_file_location("admin_fixture", root / "core/tests/admin/conftest.py")
    fixture = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fixture)
    from vade.skill.loader import SkillLoader

    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Vade disposable loopback fixture")])
    now = datetime.datetime.now(datetime.timezone.utc)
    ip = ipaddress.ip_address("127.0.0.1")
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now - datetime.timedelta(minutes=5))
            .not_valid_after(now + datetime.timedelta(hours=1))
            .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ip)]), critical=False)
            .add_extension(x509.BasicConstraints(ca=True, path_length=0), critical=True)
            .sign(key, hashes.SHA256()))
    tls = directory / "loopback.pem"
    tls.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    secret = directory / "key.pem"
    secret.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                         serialization.NoEncryption()))
    with socket.socket() as sock:
        sock.bind((str(ip), 0))
        authority = f"{ip}:{sock.getsockname()[1]}"
        fixture.ADMIN_HOST = authority
        ctx = fixture.make_context(directory)
        if data is not None:
            # Same store as Core's data listener; the admin listener is still isolated.
            owner, _, url, base = data
            ctx.pairing.close()
            ctx.pairing = owner.pairing
            ctx.registry = owner.registry
            ctx.registry_api = owner.registry_api
            ctx.whitelist = owner.whitelist
            ctx.app_config = owner.config
            ctx._app = owner
            if data_loop is not None:
                ctx.memory = owner.memory_port
            (directory / "module.json").write_text(json.dumps({
                "url": url, "ca": str(base / "tls" / "server.crt"),
            }), encoding="utf-8")
        ctx.config.allowed_hosts = frozenset({authority})
        ctx.skills = SkillLoader(directory / "skills", tool_snapshot=[])
        page_check = data is not None and os.environ.get("VADE_TEST_PAGE_ONLY") == "1"
        # The cold Compose render checks do not exercise forced renewal.
        # Keep the short expiry for the separate rotation and SSE suite.
        ctx.sessions.access_ttl_s = 45 if data is None else (30 if page_check or data_loop is not None else 8)
        if os.environ.get("VADE_TEST_INVITE_TLS") == "1":
            from vade.identity.tls import self_signed_invitation_pin

            ctx.setup.tls_pin = self_signed_invitation_pin(tls)
            ctx.sessions.access_ttl_s = 4
        ctx.stream.ping_s = 0.5
        app = fixture.create_admin_app(ctx)
        if os.environ.get("VADE_TEST_INVITE_TLS") == "1":
            app = get_only_hello(app)
        server = uvicorn.Server(uvicorn.Config(app, log_level="error", access_log=False,
                                              ssl_certfile=str(tls), ssl_keyfile=str(secret)))
        if data_loop is None:
            thread = threading.Thread(target=server.run, kwargs={"sockets": [sock]}, daemon=True)
            thread.start()
        else:
            # Match the CLI: separately authenticated listeners share one event
            # loop, including C-16 futures owned by the module connection.
            running = asyncio.run_coroutine_threadsafe(server.serve(sockets=[sock]), data_loop)
        try:
            for _ in range(500):
                if server.started:
                    break
                time.sleep(.02)
            if not server.started:
                raise RuntimeError("loopback admin fixture failed to start")
            # Private pipe to the test. Never place a ticket in a command line or a test log.
            print("READY", tls, flush=True)
            print(ctx.setup.create_ticket()["bind_url"], flush=True)
            if os.environ.get("VADE_TEST_INVITE_TLS") == "1":
                expired = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
                           .serial_number(x509.random_serial_number()).not_valid_before(now - datetime.timedelta(days=2))
                           .not_valid_after(now - datetime.timedelta(days=1))
                           .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ip)]), critical=False)
                           .sign(key, hashes.SHA256()))
                print(base64.b64encode(expired.public_bytes(serialization.Encoding.DER)).decode("ascii"), flush=True)
                print(ctx.setup.create_ticket()["bind_url"], flush=True)
            peers = data is None and os.environ.get("VADE_TEST_ADMIN_PEERS") == "1"
            if peers:
                print(ctx.setup.create_ticket()["bind_url"], flush=True)
            if page_check:
                from vade.identity.pairing import Purpose
                print(str(base / "tls" / "server.crt"), flush=True)
                print(url, flush=True)
                print(owner.pairing.create(Purpose.BROWSER), flush=True)
            request = sys.stdin.readline()
            if request == "verify-peers\n" and peers:
                from vade.audit.reader import AuditReader
                received = AuditReader(ctx.audit.path).query(kind="device.revoked", limit=10)["items"]
                if len(received) != 1 or len(ctx.devices.public_list()) != 1:
                    raise RuntimeError("unexpected device revocation audit")
                print("DEVICE-AUDIT-OK", flush=True)
            if request == "verify-memory\n" and data_loop is not None:
                from vade.audit.reader import AuditReader
                changes = [row for row in AuditReader(ctx.audit.path).query(limit=200)["items"]
                           if row.get("kind", "").startswith("memory.")]
                if sorted(row["kind"] for row in changes) != [
                    "memory.archive", "memory.promote", "memory.restore",
                ] or "待整理记录" in json.dumps(changes, ensure_ascii=False):
                    raise RuntimeError("unexpected memory audit coverage")
                print("MEMORY-AUDIT-OK", flush=True)
        finally:
            server.should_exit = True
            if data_loop is None:
                thread.join(5)
            else:
                running.result(8)
            ctx.audit.close()


if __name__ == "__main__":
    with TemporaryDirectory() as tmp:
        root = Path(sys.argv[1]).resolve()
        if not os.environ.get("VADE_TEST_SDK_WHEEL"):
            serve(root, Path(tmp))
        else:
            sys.path[:0] = [str(root / "core"), str(root / "protocol/core/python")]
            spec = importlib.util.spec_from_file_location("module_fixture", root / "core/tests/e2e/test_ui_modules_ws.py")
            live = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(live)
            data = Path(tmp) / "data"
            data.mkdir()
            create = live.live_core.__wrapped__
            from pytest import MonkeyPatch

            # The only callable in this isolated listener is the fixture’s local
            # Ping. Declare exactly that synthetic tool; never infer policy from
            # module manifests or change a real Core's trust defaults.
            configure = live.load_config

            def loopback_config(*, cli):
                if cli.get("core.data_dir") != str(data) or cli.get("core.listen") != "127.0.0.1:0":
                    raise ValueError("expected isolated module fixture")
                return configure(cli={**cli, "policy.tool_risk": {"com.example.handoff": {"ping": "low"}}})

            with MonkeyPatch.context() as isolated:
                isolated.setattr(live, "load_config", loopback_config)
                optional = {"monkeypatch": isolated} if "monkeypatch" in inspect.signature(create).parameters else {}
                listener = create(data, SimpleNamespace(param="wss"), **optional)
                loop = None
                if os.environ.get("VADE_TEST_MEMORY_ONLY") == "1":
                    class FixtureDataServer(uvicorn.Server):
                        async def serve(self, *args, **kwargs):
                            self.data_loop = asyncio.get_running_loop()
                            captured.append(self.data_loop)
                            return await super().serve(*args, **kwargs)

                    captured = []
                    with MonkeyPatch.context() as capture:
                        capture.setattr(uvicorn, "Server", FixtureDataServer)
                        bindings = next(listener)
                    loop, = captured
                else:
                    bindings = next(listener)
                try:
                    serve(root, Path(tmp), data=bindings, data_loop=loop)
                finally:
                    next(listener, None)
