"""Local C-16 UI checks: a small provider or the separately supplied real memory checkout."""

import os
from pathlib import Path
import sys
import time


def fixture(data: Path):
    """The SDK launcher has isolated the data root, peer, keys and CA before calling us."""
    checkout = os.environ.get("VADE_TEST_MEMORY_ROOT")
    if not checkout:
        return _contract_fixture(), None

    src = (Path(checkout) / "src").resolve(strict=True)
    if not (src / "memory_module/server.py").is_file():
        raise ValueError("expected the checked-out memory module")
    sys.path.insert(0, str(src))
    from memory_module import server
    from memory_module.embed import FakeEmbedding
    from memory_module.settings import MemorySettings
    from memory_module.store import new_ulid

    if Path(server.__file__).resolve() != src / "memory_module/server.py":
        raise RuntimeError("unexpected memory provider")
    settings = MemorySettings(data_dir=data / "memory", embedding_dim=8, global_capacity=100,
                              session_capacity=50, session_inject_char_limit=4200, recall_token_limit=800)
    # Real module and SQLite, deterministic embedding rather than a third-party service.
    service = server.MemoryService(settings, embedder=FakeEmbedding(dim=8))
    try:
        for index in range(26):
            service.call_tool("remember", {"text": f"常规记录 {index}"})
        service.backend.staging_put("待整理记录", "user:default", new_ulid(), [1.0] + [0.0] * 7, .6)
        return server.build_app(service), service
    except BaseException:
        service.close()
        raise


def _contract_fixture():
    """Used when CI only has Core + the SDK. This is not evidence for the SQLite module."""
    from vade_sdk import ModuleApp, ToolSpec

    module = ModuleApp("com.example.memory", "1.0.0", instance_id="main")
    module.add_tool(ToolSpec("ping", lambda: {"ok": True}, "Not called by the memory page"))
    created = int(time.time())
    rows = [{"id": f"normal-{i}", "text": f"常规记录 {i}", "layer": "global", "status": "active",
             "namespace": "user:default", "created_at": created - i} for i in range(26)]
    rows.append({"id": "temporary", "text": "待整理记录", "layer": "global", "status": "staging",
                 "namespace": "user:default", "created_at": created})

    def selected(params):
        return next(row for row in rows if row["id"] == params["id"])

    def listing(params):
        status = params.get("status") or "active"
        result = [row for row in rows if row["status"] == status
                  and (not params.get("q") or params["q"] in row["text"])]
        start = int(params.get("cursor") or 0)
        end = start + params.get("limit", 50)
        return {"items": result[start:end], "next_cursor": str(end) if len(result) > end else None}

    def stats(_):
        def count(state):
            return sum(row["status"] == state for row in rows)
        return {"global_count": count("active"), "staging_count": count("staging"),
                "archived_count": count("archived"), "global_limit": 100}

    def promote(params):
        row = selected(params)
        assert row["status"] == "staging"
        row.update(id="promoted", status="active")
        return {"ok": True}

    def archive(params):
        row = selected(params)
        assert row["status"] == "active" and params["reason"]
        row.update(status="archived")
        return {"ok": True}

    def restore(params):
        row = selected(params)
        assert row["status"] == "archived"
        row.update(status="active")
        return {"ok": True}

    module.on_rpc("memory/admin_get", lambda params: {**selected(params), "chain": []})
    for name, handler in (("list", listing), ("stats", stats), ("promote", promote),
                          ("archive", archive), ("restore", restore)):
        module.on_rpc(f"memory/admin_{name}", handler)
    return module
