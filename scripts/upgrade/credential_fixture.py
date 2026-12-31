# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Loopback-only Audiobookshelf scope fixture for the D01.4 signed upgrade
driver (D01.1 credentials_scope lane).

This is the productionized form of the coordinator's route-authority fixture
(abs_scope_fixture.py, alias mode) measured in the successful signed API 29
diagnostic (device-diagnostic-phased). It exists as a COMPANION HOST MODULE
because the lane needs a real HTTP listener with threads and sockets on the
host; inlining it in upgrade_driver.py would entangle the driver's stdlib
install/verify flow with server lifecycle. The driver imports it lazily and
ONLY when the manifest enables the credential lane, so the ordinary runner
never loads it. Physical devices need exactly the same host-side listener +
`adb reverse` tuple as emulators, so nothing here is emulator-specific.

One listener serves BOTH loopback origins (the measured fixture shape):
the configured authority is `Host: 127.0.0.1:<device port>` and the
redirected authority is `Host: localhost:<device port>` — the SAME assigned
guest port for both, reached through ONE exact owned `adb reverse` tuple.
The listener is a one-request HTTP/1.0 listener: every connection carries
exactly one request.

Request attribution and evidence:

- SEQUENCES ARE ASSIGNED AT THE SOCKET-ACCEPT BOUNDARY, before the worker
  thread parses anything: a request line read at that boundary with BLOCKED
  headers is already counted and remains pre-boundary. Completion is
  recorded separately on the same event; snapshots are deep
  copies, so archived JSON can never be aliased or mutated.
- Auth presence is recorded AS SOON AS the headers are parsed (even when
  the request is later rejected, dispatches no handler, or the method is
  unsupported). Unsupported methods and request-parser rejections are
  captured as redacted events; the method is taken from the actual request
  line, and no unverifiable method/auth is ever claimed (an unresolved
  connection reports empty method and no route claim).
- The 302 Location carries a ONE-USE receiver ID issued by the fixture
  only; the anonymous envelope must present that exact unused ID, which is
  consumed on first use. Orphan (unknown/missing) and duplicate envelopes
  are recorded as such, serve 404, and can never prove a restore.
- POST /login is accepted ONLY on the configured authority; the same POST
  on the other authority is rejected outright EVEN with the known
  synthetic pair — and is still recognized (route "login") so it
  invalidates the phase. Any method /login is recognized.
- `seal()` quiesces the listener (no new accepts, bounded in-flight
  drain), conservatively accounts for incomplete/unknown connections
  (distinguishing socket-only EOF from unparsed data), and FREEZES one
  snapshot: the verdict and the archive derive from that same frozen
  capture, so a credential header arriving while teardown runs fails the
  verdict rather than appearing only in the archive.
- Redaction contract: events never carry raw sign-in values, raw headers
  or the token — only presence/match booleans and opaque one-use receiver
  IDs; `redact(text)` strips all three synthetic values (including the
  returned token) for the driver's archive channels. No real accounts:
  the credentials are generated per instantiation (`D01ScopeFixture` /
  random hex) and live only in this process.
"""

import hmac
import json
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit


_HTTP_TOKEN = rb"[!#$%&'*+.^_\x60|~0-9A-Za-z-]+"
_URI_TARGET = rb"/(?!/)(?:[A-Za-z0-9._~!$&'()*+,;=:@/?-]|%[0-9A-Fa-f]{2})*"
_REQUEST_LINE = re.compile(_HTTP_TOKEN + b" " + _URI_TARGET + rb" HTTP/1\.[01]\r\n")
_CONTENT_LENGTH = re.compile(r"(?:0|[1-9][0-9]{0,3})")
_MAX_REQUEST_BODY = 1024


class CredentialScopeFixture:
    """The measured single-listener scope fixture (alias mode): the state
    container for the synthetic account, the issued/consumed one-use
    receivers, the ordered event list, and the frozen sealed snapshot."""

    def __init__(self):
        self.configured_device_port = None
        self.username = "D01ScopeFixture"
        self.password = secrets.token_hex(12)
        self._token = secrets.token_hex(16)
        self._lock = threading.Lock()
        self._events = []
        # one-use redirect receiver IDs issued by this fixture only
        self._issued_receivers = set()
        self._consumed_receivers = set()
        self._server = None
        self._thread = None
        self._sealed = None
        self._connection_seqs = {}

    def __enter__(self):
        self._server = _TrackerServer(("127.0.0.1", 0), self)
        self._thread = threading.Thread(target=self._server.serve_forever,
                                        daemon=True)
        self._thread.start()
        return self

    def __exit__(self, *_):
        self.seal()

    @property
    def host_port(self):
        if self._server is None:
            raise RuntimeError("the credential fixture is not listening")
        return self._server.server_port

    def set_device_port(self, port):
        """Bind the assigned guest port: BOTH origins use it (configured
        `127.0.0.1:<guest>`, redirect Location `localhost:<guest>`)."""
        port = int(port)
        if not 0 < port <= 65535:
            raise ValueError(f"invalid assigned guest port {port!r}")
        self.configured_device_port = port

    def connection_accepted(self, client_address):
        """ACCEPT-boundary accounting: registers the connection's OWN
        mutable ingress event (the live dict inside the ordered list) under
        its client address; later completions upgrade the SAME event, and
        snapshots are deep copies."""
        with self._lock:
            event = {
                "sequence": len(self._events) + 1,
                "monotonic_ns": time.monotonic_ns(),
                "method": "",
                "authority": "",
                "route": "unresolved-connection",
                "status": None,
                "authorization_present": False,
                "authorization_matched_fixture": False,
                "login_matched_fixture": False,
                "response_completed": False,
                "connection_eof": False,
                "handler_finished": False,
                "request_framing_complete": False,
                "unparsed_request": False,
            }
            self._events.append(event)
            self._connection_seqs[client_address] = event

    def lookup_connection(self, client_address):
        with self._lock:
            return self._connection_seqs.get(client_address)

    def connection_finished(self, client_address):
        with self._lock:
            self._connection_seqs.pop(client_address)["handler_finished"] = True

    def seal(self):
        """Stop accepting, drain bounded handlers, and freeze the ledger."""
        with self._lock:
            if self._sealed is not None:
                return json.loads(json.dumps(self._sealed))
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
            self._server = None
        if self._thread is not None:
            self._thread.join(timeout=5)
            self._thread = None
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            with self._lock:
                if all(event["handler_finished"] for event in self._events):
                    break
            time.sleep(0.05)
        with self._lock:
            for event in self._events:
                if not event["response_completed"]:
                    event["sealed"] = True
            self._sealed = json.loads(json.dumps(self._events))
            return json.loads(json.dumps(self._sealed))

    def snapshot(self):
        """The FROZEN sealed snapshot once sealed (the verdict and the
        archive derive from the same capture); live deep copies before
        sealing."""
        if self._sealed is not None:
            return json.loads(json.dumps(self._sealed))
        with self._lock:
            return json.loads(json.dumps(self._events))

    def snapshot_count(self):
        """The sequence boundary marker (the diagnostic's
        `predecessor_last_sequence` semantics): ingress-assigned, so an
        in-flight response completing after the cursor stays pre-cursor."""
        with self._lock:
            return len(self._events)

    def redact(self, text):
        """Strip ALL synthetic credential values — the returned token and
        both sign-in values — from any archive channel."""
        for secret in (self._token, self.password, self.username):
            if secret:
                text = text.replace(secret, "[REDACTED]")
        return text


class _TrackerServer(ThreadingHTTPServer):
    """A ThreadingHTTPServer that assigns the connection's ingress sequence
    in the ACCEPT loop, BEFORE the worker thread parses any byte. The
    sequence is registered under the connection's client address — the SAME
    address tuple the handler later receives (one-request HTTP/1.0
    connections: the ephemeral ports are unique per connection)."""

    daemon_threads = True

    def __init__(self, address, fixture):
        self._fixture = fixture
        super().__init__(address, _ScopeRequest)

    def process_request(self, request, client_address):
        request.settimeout(3)
        self._fixture.connection_accepted(client_address)
        super().process_request(request, client_address)

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self._fixture.connection_finished(client_address)


class _RequestHeaders:
    """Validate the wire block while the standard parser reads it."""

    _field = re.compile(_HTTP_TOKEN + rb":[\t\x20-\x7e\x80-\xff]*\r\n")

    def __init__(self, stream):
        self.stream = stream
        self.terminated = False
        self.valid = True

    def readline(self, limit):
        line = self.stream.readline(limit)
        if line == b"\r\n":
            self.terminated = True
        elif line and not self._field.fullmatch(line):
            self.valid = False
        return line


class _ScopeRequest(BaseHTTPRequestHandler):
    """The one-request HTTP/1.0 handler. The fixture is reached through
    `self.server._fixture` (never a closure over the accept thread)."""

    protocol_version = "HTTP/1.0"

    def log_message(self, *_):
        pass  # never log raw requests (headers/paths stay out of stderr)

    @property
    def _fixture(self):
        return self.server._fixture

    @property
    def seq(self):
        return self._fixture.lookup_connection(self.client_address)

    def authority(self):
        hosts = self.headers.get_all("Host") or []
        port = self._fixture.configured_device_port
        if port is not None and hosts == [f"127.0.0.1:{port}"]:
            return "configured"
        if port is not None and hosts == [f"localhost:{port}"]:
            return "redirect"
        return "unexpected"

    @staticmethod
    def route_of(path):
        if urlsplit(path).path == "/login":
            return "login"
        if urlsplit(path).path == "/api/libraries":
            return "libraries"
        if urlsplit(path).path == "/library-envelope":
            return "library-envelope"
        return "unexpected"

    def event(self):
        """The connection's OWN ingress event (assigned at the accept
        boundary under this handler's client address)."""
        return self._fixture.lookup_connection(self.client_address)

    def parse_request(self):
        stream = self.rfile
        wire_headers = _RequestHeaders(stream)
        self.rfile = wire_headers
        try:
            ok = super().parse_request()
        finally:
            self.rfile = stream
        if not ok:
            return False
        lengths = self.headers.get_all("Content-Length") or ["0"]
        length_field = lengths[0].strip(" \t")
        if (not _REQUEST_LINE.fullmatch(self.raw_requestline)
                or not wire_headers.terminated or not wire_headers.valid
                or self.headers.defects or self.headers.get_all("Transfer-Encoding")
                or len(lengths) != 1 or not _CONTENT_LENGTH.fullmatch(length_field)):
            self.send_error(400)
            return False
        length = int(length_field)
        if length > _MAX_REQUEST_BODY or (length and self.command in ("GET", "HEAD")):
            self.send_error(400)
            return False
        # auth presence and the request's shape are recorded AS SOON AS the
        # headers are parsed — even when the request is later rejected
        # (unsupported method, wrong authority, parser errors downstream)
        event = self.event()
        if event is not None:
            with self._fixture._lock:
                event["method"] = self.command if self.command in (
                    "GET", "POST", "HEAD", "PUT", "PATCH", "DELETE", "OPTIONS",
                    "TRACE", "CONNECT") else "OTHER"
                event["authority"] = self.authority()
                event["route"] = self.route_of(self.path)
                event["authorization_present"] = \
                    bool(self.headers.get_all("Authorization"))
        try:
            self._body = self.rfile.read(length) if length else b""
        except OSError:
            self._body = b""
        if len(self._body) != length:
            if event is not None:
                with self._fixture._lock:
                    event["unparsed_request"] = True
            self.send_error(400)
            return False
        if event is not None:
            with self._fixture._lock:
                event["request_framing_complete"] = True
        return True

    def send_error(self, code, message=None, explain=None):
        event = self.event()
        if event is not None and event["route"] == "unresolved-connection":
            with self._fixture._lock:
                event["unparsed_request"] = True
        completed = False
        try:
            super().send_error(code)
            self.wfile.flush()
            completed = True
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        if event is not None:
            self.complete(event, code, response_completed=completed)

    def handle(self):
        self.raw_requestline = None
        try:
            super().handle()
        finally:
            event = self.event()
            if event is not None and event["route"] == "unresolved-connection":
                with self._fixture._lock:
                    event["connection_eof"] = self.raw_requestline == b""
                    event["unparsed_request"] = self.raw_requestline != b""

    def complete(self, event, status, authorized=False, login_matched=False,
                 response_completed=True, **extra):
        with self._fixture._lock:
            event["status"] = status
            headers = getattr(self, "headers", None)
            if headers is not None:
                event["authorization_present"] = bool(headers.get_all("Authorization"))
            event["authorization_matched_fixture"] = authorized
            event["login_matched_fixture"] = login_matched
            event["response_completed"] = response_completed
            event.update(extra)

    def reply(self, event, status, payload=None, location=None,
              authorized=False, login_matched=False, **extra):
        try:
            body = (json.dumps(payload).encode()
                    if payload is not None else b"")
            self.send_response(status)
            self.send_header("Content-Length", str(len(body)))
            if body:
                self.send_header("Content-Type", "application/json")
            if location:
                self.send_header("Location", location)
            self.end_headers()
            self.wfile.write(body)
            self.wfile.flush()
            completed = True
        except (BrokenPipeError, ConnectionResetError,
                ConnectionAbortedError):
            completed = False
        self.complete(event, status, authorized=authorized,
                      login_matched=login_matched,
                      response_completed=completed, **extra)

    def do_HEAD(self):
        # an unsupported method is still a captured, redacted event
        self.reply(self.event(), 405)

    def do_POST(self):
        event = self.event()
        if event["route"] != "login" or self.authority() != "configured":
            # POST /login is accepted ONLY on the configured authority: the
            # same POST on the other authority is rejected OUTRIGHT even
            # with the known synthetic pair — and stays recognized as a
            # LOGIN attempt (a blocked attempt still invalidates the phase)
            self.reply(event, 404)
            return
        try:
            body = json.loads(self._body)
        except (UnicodeError, ValueError):
            body = None
        matched = (body == {"username": self._fixture.username,
                            "password": self._fixture.password})
        status = (200 if matched
                  and not self.headers.get_all("Authorization") else 401)
        account = {"user": {"username": self._fixture.username,
                            "token": self._fixture._token}}
        self.reply(event, status,
                   account if status == 200 else None,
                   login_matched=matched)

    def do_GET(self):
        event = self.event()
        authorization = self.headers.get_all("Authorization") or []
        if event["route"] == "libraries":
            if self.authority() == "configured":
                matched = (len(authorization) == 1 and hmac.compare_digest(
                    authorization[0].encode(),
                    f"Bearer {self._fixture._token}".encode()))
                if matched:
                    receiver = secrets.token_urlsafe(6)
                    with self._fixture._lock:
                        self._fixture._issued_receivers.add(receiver)
                    port = self._fixture.configured_device_port
                    location = (f"http://localhost:{port}"
                                f"/library-envelope?r={receiver}"
                                if port is not None else None)
                    self.reply(event, 302, location=location,
                               authorized=True, redirect_issued=receiver)
                else:
                    self.reply(event, 401)
            else:
                self.reply(event, 404)
        elif event["route"] == "library-envelope":
            receiver = (parse_qs(urlsplit(self.path).query).get("r")
                        or [None])[0]
            fixture = self._fixture
            with fixture._lock:
                usable = (receiver is not None
                          and receiver in fixture._issued_receivers
                          and receiver not in fixture._consumed_receivers)
                if usable:
                    fixture._consumed_receivers.add(receiver)
            if self.authority() != "redirect" or not usable:
                # an orphan (unknown/missing) or duplicate envelope can
                # never prove a restore — recorded as such
                self.reply(event, 404, orphan_envelope=True)
                return
            if authorization:
                self.reply(event, 403)
                return
            libraries = {"libraries": [{
                "id": "d01-fixture-library",
                "name": "D01 fixture library",
                "folders": [],
            }]}
            self.reply(event, 200, libraries, redirect_consumed=receiver)
        else:
            self.reply(event, 404)
