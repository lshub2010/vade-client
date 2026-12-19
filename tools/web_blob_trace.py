"""Test-only Playwright observer. Keep no request bodies, proof or cookie values."""
import re
from urllib.parse import urlsplit


class BlobTrace:
    def __init__(self, origin):
        self.origin = origin
        self.writes = []
        self.owner = self.chunk_id = None
        self.probes = self.expected = self.invalid = 0

    def pairing(self, page):
        assert self.owner is None
        self.owner = page
        self.expected += 1

    def paired(self):
        assert self.owner is not None and self.probes == self.expected and not self.invalid, "unexpected discovery"
        self.owner = None

    def observe(self, page, reply):
        request = reply.request
        mode = request.header_value
        if request.method == "OPTIONS":
            # Explicit capability discovery, not an upload or a browser CORS preflight.
            # Some Chromium/Playwright versions omit Sec-Fetch-Mode in request interception.
            valid = (page is self.owner and self.probes + 1 == self.expected
                     and reply.url == request.url == self.origin + "/ui/blob/read"
                     and request.redirected_from is None and reply.status == 204
                     and mode("origin") == self.origin and mode("sec-fetch-mode") in (None, "same-origin")
                     and all(mode(k) is None for k in ("cookie", "authorization", "x-vade-csrf",
                                                       "x-vade-session-token", "access-control-request-method"))
                     and request.post_data_buffer is None and reply.header_value("set-cookie") is None
                     and reply.header_value("x-vade-blob-read") == "owner-post-v1")
            if valid:
                self.probes += 1
            else:
                self.invalid += 1
            return
        url = urlsplit(reply.url)
        key = re.fullmatch(r"/ui/blob/upload/(upl_[0-9a-z]{26})(/complete)?", url.path)
        business = (request.method, reply.status)
        valid = (request.url == reply.url and not url.fragment and request.redirected_from is None
                 and f"{url.scheme}://{url.netloc}" == self.origin)
        if len(self.writes) == 0 and business == ("POST", 201) and reply.url == self.origin + "/ui/blob":
            self.chunk_id = None
        elif len(self.writes) == 1 and business == ("PUT", 200) and key and not key[2] and url.query == "offset=0":
            self.chunk_id = key[1]
        elif len(self.writes) == 2 and business == ("POST", 201) and key and key[2] and not url.query and key[1] == self.chunk_id:
            self.chunk_id = None
        else:
            valid = False
        if not valid:
            self.invalid += 1
        self.writes.append(business)

    def finish(self, upload):
        assert self.owner is None and self.expected > 0 and self.probes == self.expected and not self.invalid, (
            self.expected, self.probes, self.invalid)
        assert self.writes == ([("POST", 201), ("PUT", 200), ("POST", 201)] if upload else []), self.writes

def valid_wire_probe(scope, origin):
    """The fixture sees fetch metadata even when Playwright's interception does not."""
    headers = scope["headers"]
    required = {b"origin": origin.encode("ascii"), b"sec-fetch-mode": b"same-origin",
                b"sec-fetch-site": b"same-origin"}
    forbidden = {b"cookie", b"authorization", b"x-vade-csrf", b"x-vade-session-token",
                 b"access-control-request-method"}
    return (scope["method"] == "OPTIONS" and scope["raw_path"] == b"/ui/blob/read"
            and not scope["query_string"] and not any(k in forbidden for k, _ in headers)
            and all([v for k, v in headers if k == key] == [want] for key, want in required.items()))
