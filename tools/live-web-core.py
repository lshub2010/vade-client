"""Disposable TLS loopback server for test-web-session.py. No account, cloud model or admin."""

import asyncio
from collections import Counter
import json
from datetime import datetime, timedelta, timezone
import gc
import importlib.util
import ipaddress
from pathlib import Path
import socket
import sys
import time

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID
from starlette.staticfiles import StaticFiles
import uvicorn
from web_blob_trace import valid_wire_probe


def make_tls(directory: Path):
    """Create a new, short-lived CA for just the disposable browser profile."""
    ca = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    site = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def name(subject):
        return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, subject)])

    label = "Vade local UI fixture"

    def base(subject, key):
        now = datetime.now(timezone.utc)
        return (x509.CertificateBuilder().subject_name(name(subject)).issuer_name(name(label))
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(now - timedelta(minutes=5)).not_valid_after(now + timedelta(hours=1)))

    root = (base(label, ca)
            .add_extension(x509.BasicConstraints(ca=True, path_length=0), critical=True)
            .add_extension(x509.KeyUsage(True, False, False, False, False, True, True, None, None), critical=True)
            .sign(ca, hashes.SHA256()))
    host = (base("127.0.0.1", site)
            .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
            .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]), critical=False)
            .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]),
                           critical=False)
            .sign(ca, hashes.SHA256()))
    (directory / "root.pem").write_bytes(root.public_bytes(serialization.Encoding.PEM))
    (directory / "site.pem").write_bytes(host.public_bytes(serialization.Encoding.PEM))
    (directory / "site.key").write_bytes(site.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))


async def main(root: Path, distribution: Path, directory: Path, *, models=False, usage=False, draft=False):
    sys.path[:0] = [str(root / "core"), str(root / "protocol/core/python")]
    spec = importlib.util.spec_from_file_location("fixture", root / "core/tests/e2e/test_blob_token_ws.py")
    fixture = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fixture)
    from vade.identity.pairing import Purpose
    from vade.loop.engine import TurnOutcome

    make_tls(directory)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        endpoint = f"127.0.0.1:{sock.getsockname()[1]}"
        model_config = None
        if models or usage or draft:
            # On draft reattachment the client also checks model availability. Give the
            # test a real resolver instead of an unresolved-model banner above the editor.
            # A single text-only builtin, served by the offline executor
            # below. Discovery is disabled in module mode; no external provider is involved.
            model_config = directory / "model.toml"
            model_config.write_text(
                f'[llm]\nprovider = "module"\nbase_url = "https://{endpoint}/fixture"\n'
                'model = "plain"\ndefault_model = "builtin/plain"\nfallback_to_builtin = true\n'
                '[llm.capabilities]\ninput_modalities = ["text"]\nsupports_tools = false\n',
                encoding="utf-8",
            )
        config = fixture.load_config(toml_path=model_config, environ={}, cli={
            "core.data_dir": str(directory / "data"), "core.listen": endpoint,
            "server.ui_origins": [f"https://{endpoint}"],
            **({"usage.session_tokens": 100, "usage.warn_ratio": 0.8} if usage else {}),
        })
        app = fixture.App(config)
        await app.startup()
        assert {"session", "router"} <= fixture.install_components(app, strict=False)
        dispatched = fixture.make_rpc_handler(app)
        # Deliberately observe only public method names, bounded limits and test IDs.
        # Never retain raw request frames, bodies, credentials or proofs.
        counts = Counter()
        task = None
        first_session = None
        child_id = None
        active = False
        drafts = False

        async def counted(connection, message):
            nonlocal first_session
            method = message.get("method")
            if models and method in ("session/model.get", "session/model.set", "model/list", "model/discover", "ui/submit"):
                counts[method] += 1
                params = message.get("params", {})
                if method == "model/list" and isinstance(params.get("if_revision"), int):
                    counts["conditional"] += 1
                if method == "ui/submit":
                    parts = params.get("content", [])
                    if len(parts) == 1 and parts[0].get("type") == "file" and parts[0].get("mime") == "image/png":
                        counts["png_file"] += 1
            if usage and method in ("session/usage.get", "ui/submit", "model/discover", "session/close"):
                counts[method] += 1
                if method == "ui/submit" and not first_session:
                    first_session = message.get("params", {}).get("session_id")
            if drafts and method in ("ui/attach", "ui/detach", "ui/submit"):
                counts[method] += 1
                if method == "ui/submit":
                    parts = message.get("params", {}).get("content")
                    if parts == [{"type": "text", "text": "short"}]:
                        counts["corrected"] += 1
            if active and method in ("task/log_tail", "task/list", "task/cancel", "subagent/list", "subagent/get"):
                counts[method] += 1
                params = message.get("params", {})
                if method == "task/log_tail":
                    if not (0 < params.get("lines", 0) <= 200 and 0 < params.get("max_bytes", 0) <= 65_536):
                        counts["over_limit"] += 1
                    if params.get("follow"):
                        counts["following"] += 1
                if method == "task/cancel" and (task is None or params.get("task_id") != task.task_id):
                    counts["wrong_task"] += 1
                if method == "subagent/list" and first_session and params.get("session_id") == first_session:
                    counts["scoped"] += 1
            if active and method == "ui/attach" and child_id:
                target = message.get("params", {}).get("session_id")
                if target == child_id:
                    counts["child"] += 1
                if target == first_session and counts["child"]:
                    counts["returned_to_parent"] += 1
            result = await dispatched(connection, message)
            if models and method == "session/model.set":
                params = message.get("params", {})
                selected = app.session.resolve_model(params.get("session_id"))
                if selected.resolved and selected.model_id == "builtin/plain":
                    if selected.source == "session" and params.get("model_id") == "builtin/plain":
                        counts["pinned"] += 1
                    elif selected.source == "global" and params.get("model_id", "") is None:
                        counts["cleared"] += 1
            if usage and method == "session/close":
                target = message.get("params", {}).get("session_id")
                if target == first_session and app.session.get_session(target).state == "closed":
                    counts["closed"] += 1
                else:
                    counts["foreign"] += 1
            if usage and method == "session/usage.get":
                target = message.get("params", {}).get("session_id")
                if target == first_session:
                    report = app.session.usage.report(app.session.get_session(target))
                    if (report["total_tokens"] == report["chat"]["total_tokens"] == 84
                            and report["chat"]["turns"] == 2 and report["aux"]["total_tokens"] == 0
                            and report["budget"]["state"] == "warn" and report["budget"]["limit"] == 100
                            and report["day"]["core_total_tokens"] == report["day"]["session_tokens"] == 84
                            and report["by_model"] == [{"model_id": "builtin/plain", "turns": 2, "total_tokens": 84}]):
                        counts["matched"] += 1
                else:
                    counts["foreign"] += 1
            return result

        core = fixture.CoreApp(
            config=config, identity=app.identity, registry=app.registry, pairing=app.pairing,
            whitelist=app.whitelist, make_crypto=fixture.build_module_crypto(app),
            on_rpc=counted, blob=app.blob,
        )
        first_turn = asyncio.Event()

        async def offline(turn, content):
            nonlocal first_session, task, child_id
            if first_session is None:
                first_session = turn.session_id
                if active:
                    task = await app.tasks.spawn(kind="job", name="Local activity", session_id=turn.session_id,
                                                 turn_id=turn.id, state="running", log_available=True)
                    for index in range(1, 5_001):
                        app.tasks.append_log(task.task_id, f"local log {index}")
                    child = app.session.create_session(title="Local child")
                    child_id = child.id
                    run = await app.subagents.spawn(parent_session_id=turn.session_id, parent_turn_id=turn.id,
                                                    child_session_id=child.id, label="Local agent")
                    await app.subagents.set_running(run.run_id)
                    await app.session.submit(child_id, [{"type": "text", "text": "local child turn"}], "child-fixture")
                    await app.subagents.finish(run.run_id, "completed", result_text="Local loopback model")
            message = "Local loopback model"
            await app.session.emit(turn.session_id, "turn.delta", {
                "turn_id": turn.id, "kind": "text", "text": message, "part_index": 0,
            })
            if turn.session_id == first_session:
                first_turn.set()
            return TurnOutcome(assistant_text=message, stopped_reason="stop")

        if usage:
            from vade.llm.base import Delta

            class LocalMeter:
                async def chat(self, messages, *, tools, stream, model, attribution):
                    # Only the model is synthetic. Let the installed loop, event stream,
                    # audit writer and accounting reader process reported provider usage.
                    assert model == "builtin/plain" and stream
                    counts["model_turn"] += 1
                    incoming, outgoing = (60, 21) if counts["model_turn"] == 1 else (2, 1)
                    yield Delta(text="Local metered turn", usage={
                        "prompt_tokens": incoming, "completion_tokens": outgoing,
                        "total_tokens": incoming + outgoing, "cached_tokens": 0, "reasoning_tokens": 0,
                    })

            app.loop.llm = LocalMeter()
        else:
            app.session.set_executor(offline)
        files = StaticFiles(directory=distribution, html=True)

        probe_counts = {"valid": 0, "invalid": 0}

        async def combined(scope, receive, send):
            if scope["type"] == "http" and scope["method"] == "OPTIONS" and scope["path"].startswith("/ui/blob"):
                good = valid_wire_probe(scope, "https://" + endpoint)
                probe_counts["valid" if good else "invalid"] += 1
            if scope["type"] == "http" and not scope["path"].startswith(("/ui/", "/ws", "/healthz")):
                return await files(scope, receive, send)
            return await core(scope, receive, send)

        server = uvicorn.Server(uvicorn.Config(
            combined, loop="asyncio", log_level="error", access_log=False, lifespan="off", proxy_headers=False,
            ssl_certfile=str(directory / "site.pem"), ssl_keyfile=str(directory / "site.key"),
        ))
        # Keep setup, pairing, serving, session storage and shutdown on one loop.
        worker = asyncio.create_task(server.serve(sockets=[sock]))
        try:
            deadline = time.monotonic() + 15
            while not server.started:
                if worker.done() or time.monotonic() > deadline:
                    raise RuntimeError("loopback startup failed")
                await asyncio.sleep(.03)
            print("READY", endpoint, flush=True)
            while line := await asyncio.to_thread(sys.stdin.readline):
                if line.strip() == "blob-probes":
                    print("PROBES", json.dumps(probe_counts), flush=True)
                if line.strip() == "pair":
                    # Private pipe only. Never put a one-time code in URLs, logs or argv.
                    print("ONCE", app.pairing.create(Purpose.BROWSER), flush=True)
                if line.strip() == "draft" and not first_session:
                    drafts = True
                    print("DRAFT ready", flush=True)
                if line.strip() == "activity" and not first_session:
                    active = True
                    print("ACTIVE ready", flush=True)
                if line.strip() == "append" and task:
                    app.tasks.append_log(task.task_id, "local paused line")
                    print("LOG added", flush=True)
                if line.strip() == "progress":
                    status = app.tasks.require(task.task_id).state.value if task else "none"
                    print("PROGRESS", json.dumps(dict(counts, state=status)), flush=True)
                if line.strip() == "turn":
                    try:
                        await asyncio.wait_for(first_turn.wait(), timeout=12)
                    except TimeoutError:
                        pass
                    print("TURN", int(first_turn.is_set()), flush=True)
                if line.strip() == "closed":
                    session = app.session.get_session(first_session) if first_session else None
                    if session is None or session.archived_at is not None:
                        print("STATE missing", flush=True)
                    else:
                        # Confirm the two messages survived the transition, without printing them.
                        roles = [message.role for message in session.messages]
                        intact = roles == ["user", "assistant"]
                        print("STATE", session.state if intact else "incomplete", flush=True)
        finally:
            server.should_exit = True
            await asyncio.wait_for(worker, timeout=10)
            await app.session.close()
            await app.shutdown()


if __name__ == "__main__":
    try:
        assert sys.argv[4:] in ([], ["--models"], ["--usage"], ["--draft"])
        asyncio.run(main(*(Path(arg).resolve() for arg in sys.argv[1:4]),
                         models="--models" in sys.argv[4:], usage="--usage" in sys.argv[4:],
                         draft="--draft" in sys.argv[4:]))
    finally:
        # Release cycles of the test App while its UniFFI library is still loaded,
        # not during CPython's late module teardown.
        gc.collect()
