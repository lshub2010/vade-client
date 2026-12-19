"""Only a matching anonymous discovery may be distinguished from the three actual writes."""
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from web_blob_trace import BlobTrace, valid_wire_probe

ORIGIN = "https://127.0.0.1:17443"
ID = "upl_" + "a" * 26


def event(path="/ui/blob/read", method="OPTIONS", status=204, req=None, resp=None, **kwargs):
    url = (ORIGIN + path) if path.startswith("/") else path
    request = SimpleNamespace(method=method, url=url, redirected_from=None, post_data_buffer=None,
                              header_value=({"origin": ORIGIN, "sec-fetch-mode": "same-origin"} | (req or {})).get)
    for k, v in kwargs.items():
        setattr(request, k, v)
    return SimpleNamespace(request=request, url=url, status=status,
                           header_value=({"x-vade-blob-read": "owner-post-v1"} | (resp or {})).get)


def valid():
    trace = BlobTrace(ORIGIN)
    page = object()
    trace.pairing(page)
    trace.observe(page, event())
    trace.paired()
    return trace, page


def writes(trace, p, final=None):
    trace.observe(p, event("/ui/blob", "POST", 201))
    trace.observe(p, event(f"/ui/blob/upload/{ID}?offset=0", "PUT", 200))
    trace.observe(p, final or event(f"/ui/blob/upload/{ID}/complete", "POST", 201))


class BlobTraceTest(unittest.TestCase):
    def test_only_the_matched_pairing_and_exact_writes(self):
        t, p = valid()
        self.assertEqual(1, t.probes)
        self.assertFalse(t.writes)
        writes(t, p)
        t.finish(True)
        t, p = valid()
        t.finish(False)

    def test_near_misses_never_disappear(self):
        cases = [event(path="/ui/blob/read?x"), event(path="https://elsewhere.invalid/ui/blob/read"),
                 event(path="/ui/blob"), event(status=200), event(resp={"x-vade-blob-read": None}),
                 event(req={"origin": None}), event(req={"origin": "https://elsewhere.invalid"}),
                 event(req={"sec-fetch-mode": "cors"}), event(resp={"set-cookie": "synthetic"}),
                 event(redirected_from=object()), event(post_data_buffer=b"x")]
        cases.extend(event(req={k: "synthetic"}) for k in
                     ("cookie", "authorization", "x-vade-csrf", "x-vade-session-token", "access-control-request-method"))
        for i, response in enumerate(cases):
            with self.subTest(i=i):
                t = BlobTrace(ORIGIN)
                p = object()
                t.pairing(p)
                t.observe(p, response)
                with self.assertRaises(AssertionError):
                    t.paired()
        for failure in ("missing", "duplicate", "wrong-page", "out-of-window"):
            with self.subTest(failure=failure):
                t = BlobTrace(ORIGIN)
                p = object()
                t.pairing(p)
                if failure != "missing":
                    t.observe(object() if failure == "wrong-page" else p, event())
                if failure == "out-of-window":
                    t.paired()
                    t.observe(p, event())
                    with self.assertRaises(AssertionError):
                        t.finish(False)
                else:
                    if failure == "duplicate":
                        t.observe(p, event())
                    with self.assertRaises(AssertionError):
                        t.paired()

    def test_wrong_write_never_satisfies_the_sequence(self):
        for f in [event("/ui/blob", "POST",201), event(f"/ui/blob/upload/{ID}/complete", "POST",200),
                  event(f"/ui/blob/upload/{ID[:-1]}b/complete", "POST",201), event("/ui/blob/read","POST",201)]:
            t, p = valid()
            writes(t, p, f)
            with self.assertRaises(AssertionError):
                t.finish(True)
        t, p = valid()
        writes(t, p)
        t.observe(p, event("/ui/blob","POST",201))
        with self.assertRaises(AssertionError):
            t.finish(True)

    def test_wire_mode_origin_and_no_credentials(self):
        h=[(b"origin",ORIGIN.encode()), (b"sec-fetch-mode", b"same-origin"), (b"sec-fetch-site", b"same-origin")]
        scope=dict(method="OPTIONS",raw_path=b"/ui/blob/read",query_string=b"",headers=h)
        self.assertTrue(valid_wire_probe(scope,ORIGIN))
        for row in [dict(headers=h[1:]),dict(query_string=b"x"),dict(raw_path=b"/ui/blob"),dict(method="POST"),
                    dict(headers=h+[(b"origin",ORIGIN.encode())]),dict(headers=h[:1]+[(b"sec-fetch-mode",b"cors")]+h[2:])]:
            self.assertFalse(valid_wire_probe(scope|row,ORIGIN))
        for k in (b"cookie",b"authorization",b"x-vade-csrf",b"x-vade-session-token",b"access-control-request-method"):
            self.assertFalse(valid_wire_probe(scope|dict(headers=h+[(k,b"synthetic")]),ORIGIN))
