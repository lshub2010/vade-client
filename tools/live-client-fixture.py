"""Two independent normal browser pairings on one disposable, offline, loopback Core."""

import asyncio
import importlib.util
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import threading


def main(root: Path, *, smoke: bool = False, activity: bool = False) -> None:
    sys.path[:0] = [str(root / "core"), str(root / "protocol/core/python")]
    spec = importlib.util.spec_from_file_location("live", root / "core/tests/e2e/test_blob_token_ws.py")
    fixture = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fixture)
    from vade.identity.pairing import Purpose
    from vade.loop.engine import TurnOutcome

    with TemporaryDirectory() as directory:
        core = fixture.live_core.__wrapped__(Path(directory))
        app, http, _, _ = next(core)
        released = threading.Event()

        async def paused(turn, content):
            if activity:
                # Use real component APIs on the serving event loop; no module,
                # subprocess job or model call. Only this test's parent receives
                # one running task, while the independent run has its own ID.
                task = await app.tasks.spawn(kind="job", name="Local activity", session_id=turn.session_id,
                                             turn_id=turn.id, state="running", log_available=True)
                for index in range(1, 5_001):
                    app.tasks.append_log(task.task_id, f"local log {index}")
                child = app.session.create_session(title="Local child")
                run = await app.subagents.spawn(parent_session_id=turn.session_id,
                                                parent_turn_id=turn.id, child_session_id=child.id,
                                                label="Local agent")
                await app.subagents.set_running(run.run_id)
                await app.subagents.finish(run.run_id, "completed", result_text="fixture")
            if smoke or activity:
                await app.session.emit(turn.session_id, "turn.delta", {
                    "turn_id": turn.id, "kind": "text", "part_index": 0, "text": "done",
                })
            elif not await asyncio.to_thread(released.wait, 25):
                raise RuntimeError("fixture author was never released")
            return TurnOutcome(assistant_text="done", stopped_reason="stop")

        app.session.set_executor(paused)
        try:
            # Private pipe only: never print a pairing code in test logs or command lines.
            codes = [app.pairing.create(Purpose.BROWSER) for _ in range(1 if smoke or activity else 2)]
            print("READY", http.split(":")[-1], flush=True)
            for code in codes:
                print(code, flush=True)
            for line in sys.stdin:
                if line.strip() == "release":
                    released.set()
        finally:
            released.set()
            next(core, None)


if __name__ == "__main__":
    main(Path(sys.argv[1]), smoke=sys.argv[2:] == ["--smoke"], activity=sys.argv[2:] == ["--activity"])
