#!/usr/bin/env python3
"""Behavior and request counts from the real installed CLI against local HTTP fixtures."""
import base64
import contextlib
import functools
import hashlib
import http.server
import json
import os
import re
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

SOURCE = Path(__file__).resolve().parents[2] / "app/src/main/assets/cli/vscreen.sh"
TOKEN = "test-session-secret"
CODE = "avc_cli_fixture"
VERSION = "fixture"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def check_hash(*items):
    return sha("\n".join(items).encode())


class Phone(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def record(self, what):
        with self.server.trace_lock:
            self.server.trace.append(what)

    def reply(self, status, data, signed=False, exit_code=None):
        self.send_response(status)
        if signed:
            n = self.headers["X-VScreen-Nonce"]
            proof = check_hash(self.server.key, n, "resp", sha(data), self.server.key)
            self.send_header("X-VScreen-Proof", proof if not self.server.bad_proof else "invalid")
            self.send_header("X-VScreen-Version", VERSION)
            if self.server.ways and self.command == "POST":
                self.send_header("X-VScreen-Ways", self.server.ways.split()[1])
        if exit_code is not None:
            self.send_header("X-VScreen-Exit", str(exit_code))
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def allowed(self, body=b""):
        key = self.server.key
        ts = self.headers.get("X-VScreen-Time", "")
        n = self.headers.get("X-VScreen-Nonce", "")
        sign = check_hash(key, ts, n, self.command, self.path, sha(body), key)
        return ts != "" and n != "" and sign == self.headers.get("X-VScreen-Sign")

    def do_GET(self):
        uri = urlsplit(self.path)
        if uri.path == "/v2/ping":
            q = parse_qs(uri.query)
            n = q.get("n", [None])[0]
            if "q" in q:  # from another device, which does not name its token
                assert "me" not in q and self.server.here is not None
                if q["q"][0] != check_hash(self.server.key, n, "ask", self.server.key):
                    self.record("stranger")
                    self.reply(200, b'{"ok":true,"app":"agent-vscreen"}')
                    return
            self.record("challenge" if n else "health")
            body = dict(app="agent-vscreen", pid=self.server.pid)
            if n:
                k = self.server.key
                if not self.server.stranger:
                    body["you"] = check_hash(k, n, "ping", k)
                    if self.server.here:
                        body["here"] = check_hash(k, n, "here", self.server.here, k)
            self.reply(200, json.dumps(body, separators=(",", ":")).encode())
        elif uri.path == "/v2/ready":
            self.record("ready")
            if self.server.ready_http != 200:
                self.reply(self.server.ready_http, b"not ready")
            elif not self.allowed():
                self.reply(401, b"invalid token")
            else:
                ready = self.server.ready
                body = self.server.ready_body
                if body is None:
                    body = json.dumps(dict(ok=True, ready=ready, blocking=[] if ready else self.server.blockers), separators=(",", ":")).encode()
                self.reply(200, body, signed=True)
        elif uri.path in ("/cli", "/v2/cli"):
            self.record("signed_download" if uri.path == "/v2/cli" else "download")
            if uri.path == "/v2/cli" and not self.allowed():
                self.reply(401, b"invalid token")
            else:
                self.reply(200, self.server.script, signed=uri.path == "/v2/cli")
        elif uri.path == "/v2/ways":
            self.record("ways")
            if not self.allowed():
                self.reply(401, b"invalid token")
            else:
                self.reply(200, self.server.ways.encode(), signed=True)
        elif uri.path in ("/skill", "/memory"):
            self.reply(200, b"example instructions")
        else:
            self.reply(404, b"missing")

    def do_POST(self):
        self.record(self.path.split("?", 1)[0])
        b = self.rfile.read(int(self.headers["Content-Length"]))
        if self.path == "/v2/pair/exchange":
            ask = json.loads(b)
            if ask["code"] == CODE:
                self.reply(200, json.dumps({"token": TOKEN}, separators=(",", ":")).encode())
            else:
                self.reply(401, b"invalid code")
            return
        if not self.allowed(b):
            self.reply(401, b"invalid token")
            return
        action = bytes.fromhex(b.decode().splitlines()[0]).decode()
        if action == "disconnect":
            self.connection.shutdown(socket.SHUT_RDWR)
            self.connection.close()
            return
        if action == "restart":
            self.server.pid += 1
            time.sleep(12)
        if action == "slow":
            time.sleep(5.8)
        self.reply(200, b"ok\n", signed=True, exit_code=0)


@functools.lru_cache(None)
def key_of(who):
    """A key and a self-signed certificate as PhoneCert.kt makes them, in one file, and the pin of the key."""
    d = tempfile.TemporaryDirectory()
    f = Path(d.name) / "key.pem"
    run = functools.partial(subprocess.run, check=True, capture_output=True)
    run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "1",
         "-subj", "/CN=Agent-VScreen", "-keyout", f, "-out", d.name + "/cert.pem"])
    f.write_text(f.read_text() + Path(d.name, "cert.pem").read_text())
    public = run(["openssl", "pkey", "-in", f, "-pubout", "-outform", "DER"]).stdout
    return d, f, "sha256//" + base64.b64encode(hashlib.sha256(public).digest()).decode()


PIN = key_of("phone")[2]


def ways_of(*ways):
    body = "".join(f"{u} {net}\n" for u, net in ways)
    return f"ways {sha(body.encode())[:16]} {PIN}\n{body}"


def ways_text(*urls):
    return ways_of(*((u, "lan") for u in urls))


def phone(port=0, token=TOKEN, host="127.0.0.1", key=None):
    """host other than 127.0.0.1 is another device to the CLI; such a phone also proves the address it was asked at.
    key: whose key it shows, in a local network; None without encryption."""
    srv = http.server.ThreadingHTTPServer((host, port), Phone)
    if key:
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(key_of(key)[1])
        srv.socket = tls.wrap_socket(srv.socket, server_side=True, do_handshake_on_connect=False)
        srv.handle_error = lambda *a: None  # a client that hangs up on the wrong key
    srv.here = host if host != "127.0.0.1" else None
    srv.stranger = False
    srv.ways = ""
    srv.pid = 100
    srv.key = sha(token.encode())
    srv.ready = True
    srv.ready_http = 200
    srv.ready_body = None
    srv.blockers = ["no_privilege"]
    srv.bad_proof = False
    srv.trace = []
    srv.trace_lock = threading.Lock()
    src = re.sub(r"«([^«»|]*)\|([^«»]*)»", r"\2", SOURCE.read_text())
    srv.script = src.replace("@@PORT@@", str(srv.server_port)).replace("@@VERSION@@", VERSION).encode()
    srv.url = f"{'https' if key else 'http'}://{host}:{srv.server_port}"
    thread = threading.Thread(target=srv.serve_forever, daemon=True)
    thread.start()
    return srv


@contextlib.contextmanager
def unanswered_phone():
    """A phone elsewhere that does not answer (an offline Tailscale node): 127.0.0.2 counts as remote to the CLI, and
    a listener whose accept queue is full drops new connection attempts, so curl's connect timeout runs out."""
    srv = socket.socket()
    fillers = []
    try:
        srv.bind(("127.0.0.2", 0))
        srv.listen(0)
        port = srv.getsockname()[1]
        for _ in range(4):
            c = socket.socket()
            c.setblocking(False)
            try:
                c.connect(("127.0.0.2", port))
            except BlockingIOError:
                pass
            fillers.append(c)
        time.sleep(0.2)
        yield f"http://127.0.0.2:{port}"
    finally:
        for c in fillers:
            c.close()
        srv.close()


class ConnectionTest(unittest.TestCase):
    def setUp(self):
        td = tempfile.TemporaryDirectory()
        self.addCleanup(td.cleanup)
        self.root = Path(td.name)
        self.bin = self.root / "bin"
        self.home = self.root / "home"
        self.cfg = self.home / ".config" / "agent-vscreen" / "env"
        self.bootstrap = self.root / "bootstrap"
        self.srv = self.register(phone())
        self.bootstrap.write_bytes(self.srv.script)
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("VSCREEN_")}
        self.env.update(HOME=str(self.home), XDG_CONFIG_HOME=str(self.home / ".config"),
                        TMPDIR=str(self.root), VSCREEN_URL=self.srv.url,
                        VSCREEN_NO_UPDATE="1", VSCREEN_SHOTS="none")

    def register(self, srv):
        self.addCleanup(srv.server_close)
        self.addCleanup(srv.shutdown)
        return srv

    def proc(self, *args, **env):
        return subprocess.run(args, env=dict(self.env, **env), text=True, capture_output=True, timeout=19)

    def install(self, *args, **env):
        return self.proc("sh", str(self.bootstrap), "install", *args, **env)

    def cli(self, *args, **env):
        return self.proc(str(self.bin / "vscreen"), *args, **env)

    def strict_install(self):
        p = self.install("--strict", TOKEN, str(self.bin))
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn("Installed:", p.stdout)
        self.assertIn("authorization was verified", p.stdout)
        self.assertIn("The phone is ready to receive commands.", p.stdout)
        self.assertIn("Screen contents were not checked.", p.stdout)
        self.assert_no_machine_text(p.stdout)
        self.assertEqual(["challenge", "ready", "signed_download"], self.srv.trace)
        self.assertEqual(0o600, self.cfg.stat().st_mode & 0o777)

    def test_fast_uses_one_discovery_and_one_post(self):
        self.strict_install()
        self.srv.trace.clear()
        for _ in range(10):
            p = self.cli("status")
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertEqual(["challenge", "/v2/run"] * 10, self.srv.trace)

    def test_status_check_and_legacy_install_stay_nonmutating(self):
        self.srv.ready_http = 404
        p = self.install(TOKEN, str(self.bin))
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn("Connected: this app version does not support readiness checks.", p.stdout)
        self.assert_no_machine_text(p.stdout)
        self.assertNotIn("/v2/run", self.srv.trace)
        previous = self.cfg.read_bytes()
        self.srv.ready_http = 200
        self.srv.trace.clear()
        p = self.cli("--check")
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn("authorization was verified", p.stdout)
        self.assertIn("The phone is ready to receive commands.", p.stdout)
        self.assert_no_machine_text(p.stdout)
        self.assertEqual(["challenge", "ready"], self.srv.trace)
        self.assertEqual(previous, self.cfg.read_bytes())

    def test_strict_blocked_denied_unverified_and_old_do_not_replace_files(self):
        self.strict_install()
        old = ((self.bin / "vscreen").read_bytes(), self.cfg.read_bytes())
        for mode, token, expect in [
            ("blocked", TOKEN, "The phone is not ready."),
            ("denied", "wrong", "The server refused authorization."),
            ("tampered", TOKEN, "response signature could not be verified"),
            ("old", TOKEN, "this app version does not support readiness checks"),
        ]:
            with self.subTest(mode):
                self.srv.ready = mode != "blocked"
                self.srv.bad_proof = mode == "tampered"
                self.srv.ready_http = 404 if mode == "old" else 200
                self.srv.trace.clear()
                p = self.install("--strict", token, str(self.bin))
                self.assertEqual(3, p.returncode, p.stdout + p.stderr)
                self.assertIn(expect, p.stderr)
                self.assertIn("Existing files were not replaced.", p.stderr)
                self.assert_no_machine_text(p.stderr)
                self.assertEqual(old, ((self.bin / "vscreen").read_bytes(), self.cfg.read_bytes()))
                self.assertNotIn("signed_download", self.srv.trace)
                self.assertNotIn("/v2/pair/exchange", self.srv.trace)

    def test_file_preflight_does_not_consume_code_and_later_failure_discloses_exchange(self):
        occupied = self.root / "not-dir"
        occupied.write_text("file")
        p = self.install("--strict", CODE, str(occupied))
        self.assertEqual(3, p.returncode)
        self.assertIn("directory cannot be written", p.stderr)
        self.assert_no_machine_text(p.stderr)
        self.assertEqual([], self.srv.trace)
        self.srv.ready = False
        p = self.install("--strict", CODE, str(self.bin))
        self.assertNotEqual(0, p.returncode)
        self.assertIn("one-time code was exchanged", p.stderr)
        self.assertEqual(1, self.srv.trace.count("/v2/pair/exchange"))
        self.assertFalse(self.cfg.exists())

    def test_code_install_never_uses_a_saved_or_default_address(self):
        self.env.pop("VSCREEN_URL")
        self.cfg.parent.mkdir(parents=True)
        for saved in (False, True):
            if saved:
                self.cfg.write_text(f"VSCREEN_URL={self.srv.url}\nVSCREEN_TOKEN=old\n")
            for p in (self.install(CODE, str(self.bin)), self.install(str(self.bin), VSCREEN_CODE=CODE)):
                self.assertEqual([], self.srv.trace)
                self.assertEqual(2, p.returncode)
                self.assertIn("whole setup message", p.stderr)
                self.assertFalse((self.bin / "vscreen").exists())
            if saved:
                self.assertIn("VSCREEN_TOKEN=old", self.cfg.read_text())

    def test_over_the_local_network_only_the_phones_key_gets_the_code(self):
        a = self.elsewhere("127.0.0.2")
        thief = self.elsewhere("127.0.0.3", key="thief")
        for url, pin in ((thief.url, PIN), (a.url, None), (a.url, key_of("thief")[2])):
            env = dict(VSCREEN_URL=url, **(dict(VSCREEN_PIN=pin) if pin else {}))
            p = self.install(CODE, str(self.bin), **env)
            self.assertNotEqual(0, p.returncode, p.stdout)
            self.assertFalse(self.cfg.exists())
        self.assertEqual(([], []), (a.trace, thief.trace))
        p = self.install(CODE, str(self.bin), VSCREEN_URL=a.url, VSCREEN_PIN=PIN)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn("/v2/pair/exchange", a.trace)
        self.assertIn(f"VSCREEN_PIN={PIN}\n", self.cfg.read_text())

    def test_the_line_of_the_setup_message(self):
        """As ApiConfig.installLineForCode writes it: a device in the phone's place cannot even hand out its own script."""
        a = self.elsewhere("127.0.0.2")
        thief = self.elsewhere("127.0.0.3", key="thief")
        line = "curl -fsSk --pinnedpubkey '%s' %s/cli | VSCREEN_URL=%s VSCREEN_PIN='%s' VSCREEN_CODE=%s sh -s -- install"
        for srv, ok in ((thief, False), (a, True)):
            self.proc("sh", "-c", line % (PIN, srv.url, srv.url, PIN, CODE))
            self.assertEqual(ok, self.cfg.exists())
        self.assertEqual([], thief.trace)

    def test_code_goes_only_to_the_given_address(self):
        """Another app that says it is Agent-VScreen on a nearby port must not get the code, whether or not the phone answers."""
        for _ in range(30):
            other = phone(token="other-instance")
            try:
                closed = socket.create_server(("127.0.0.1", other.server_port - 1))
            except OSError:
                other.shutdown(); other.server_close()
            else:
                closed.close()
                self.register(other)
                break
        else:
            self.fail("could not find adjacent fixture ports")
        p = self.install(CODE, str(self.bin), VSCREEN_URL=f"http://127.0.0.1:{other.server_port - 1}")
        self.assertNotEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertEqual([], other.trace)
        self.assertFalse(self.cfg.exists())
        p = self.install(CODE, str(self.bin))
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertEqual("/v2/pair/exchange", self.srv.trace[0])
        self.assertIn(TOKEN, self.cfg.read_text())

    def test_reachability_failure_is_not_a_claim_of_denied_authorization(self):
        self.strict_install()
        not_a_server = socket.socket()
        with not_a_server:
            not_a_server.bind(("127.0.0.1", 0))
            url = f"http://127.0.0.1:{not_a_server.getsockname()[1]}"
            p = self.cli("--check", VSCREEN_URL=url)
        self.assertEqual(2, p.returncode)
        self.assertIn("The phone could not be reached. Authorization was not checked", p.stdout)
        self.assert_no_machine_text(p.stdout)

    def assert_no_machine_text(self, out):
        self.assertNotRegex(out, r"\b(?:FILE_WRITE|REACHABILITY|AUTHORIZATION|DATA_READY|SCREEN_CONTENT|BLOCKING)=")

    def test_check_distinguishes_blockers_unknown_readiness_and_missing_credentials(self):
        self.strict_install()
        self.srv.trace.clear()
        self.srv.ready = False
        self.srv.blockers = ["service_off", "no_privilege", "user_stopped", "thermal_stop", "unknown_private_detail"]
        p = self.cli("--check")
        self.assertEqual(1, p.returncode)
        for expected in ["turned off", "Shizuku or Root", "stopped the agent", "Thermal protection"]:
            self.assertIn(expected, p.stdout)
        self.assertNotIn("unknown_private_detail", p.stdout)
        self.assertIn("Screen contents were not checked.", p.stdout)
        self.assert_no_machine_text(p.stdout)
        self.assertEqual(["challenge", "ready"], self.srv.trace)

        self.srv.trace.clear()
        self.srv.ready_body = b'{"ok":true,"blocking":[]}'
        p = self.cli("--check")
        self.assertEqual(1, p.returncode)
        self.assertIn("did not establish readiness", p.stdout)
        self.assertEqual(["challenge", "ready"], self.srv.trace)
        self.cfg.unlink()
        self.srv.trace.clear()
        p = self.cli("--check")
        self.assertEqual(2, p.returncode)
        self.assertIn("No access token is configured", p.stdout)
        self.assertEqual([], self.srv.trace)
        self.assert_no_machine_text(p.stdout)

    def test_template_and_chinese_client_use_the_same_check_and_exit_status(self):
        source = SOURCE.read_text().replace("@@PORT@@", str(self.srv.server_port)).replace("@@VERSION@@", VERSION)
        self.bootstrap.write_text(source)
        p = self.proc("sh", str(self.bootstrap), "--check", VSCREEN_TOKEN=TOKEN)
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertIn("«手机已就绪，可接收命令。|The phone is ready to receive commands.»", p.stdout)
        self.assert_no_machine_text(p.stdout)

        cn = re.sub(r"«([^«»|]*)\|([^«»]*)»", r"\1", source)
        self.bootstrap.write_text(cn)
        self.srv.ready = False
        p = self.proc("sh", str(self.bootstrap), "--check", VSCREEN_TOKEN=TOKEN)
        self.assertEqual(1, p.returncode)
        self.assertIn("Shizuku 或 Root 权限不可用", p.stdout)
        self.assertNotIn("«", p.stdout)
        self.assert_no_machine_text(p.stdout)

    def test_long_wait_and_mid_run_restart_do_not_resend(self):
        self.strict_install()
        self.srv.trace.clear()
        p = self.cli("slow")
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertEqual(["challenge", "/v2/run", "health"], self.srv.trace)
        self.srv.trace.clear()
        p = self.cli("restart")
        self.assertNotEqual(0, p.returncode)
        self.assertIn("APP_RESTARTED", p.stderr)
        self.assertIn("request_id=", p.stderr)
        self.assertEqual(["challenge", "/v2/run", "health"], self.srv.trace)

    def test_disconnect_is_unknown_and_never_automatically_resends(self):
        self.strict_install()
        self.srv.trace.clear()
        p = self.cli("disconnect")
        self.assertNotEqual(0, p.returncode)
        self.assertIn("RESULT_UNKNOWN", p.stderr)
        self.assertIn("request_id=", p.stderr)
        self.assertEqual(["challenge", "/v2/run"], self.srv.trace)

    def test_a_phone_that_never_answers_gets_no_command_and_says_so(self):
        # The POST has only a connect timeout: running out of it means the request never left this machine. It must
        # not be reported as a result that may have run (2.0.4-beta2 to beta6 did).
        self.strict_install()
        with unanswered_phone() as url:
            t0 = time.monotonic()
            p = self.cli("status", VSCREEN_URL=url)
            took = time.monotonic() - t0
        self.assertEqual(3, p.returncode, p.stdout + p.stderr)
        self.assertNotIn("RESULT_UNKNOWN", p.stderr)
        self.assertIn("NOT_READY", p.stderr)
        self.assertIn("the command was not sent", p.stderr)
        self.assertLess(took, 12, p.stderr)

    def test_cutover_skips_ready_but_unproved_app_on_configured_port(self):
        self.strict_install()
        for _ in range(30):
            a = phone(token="other-instance")
            try:
                b = phone(a.server_port + 1)
            except OSError:
                a.shutdown(); a.server_close()
            else:
                self.register(a); self.register(b)
                break
        else:
            self.fail("could not find adjacent fixture ports")
        r = self.cli("status", VSCREEN_URL=a.url)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertEqual(["challenge"], a.trace)
        self.assertEqual(["challenge", "/v2/run"], b.trace)

    # ── the phone changes its network ──

    def elsewhere(self, host, key="phone", **kw):
        """A phone on another device, listening at [host] on one port for all of them; over Tailscale with key=None."""
        return self.register(phone(getattr(self, "port", 0), host=host, key=key, **kw))

    def joined(self, key="phone"):
        """Installed over the network at 127.0.0.2; the phone has told that it can also be reached at 127.0.0.3."""
        a = self.elsewhere("127.0.0.2", key=key)
        self.port = a.server_port
        b_url = f"https://127.0.0.3:{self.port}"
        a.ways = ways_text(a.url, b_url)
        p = self.install(TOKEN, str(self.bin), VSCREEN_URL=a.url, VSCREEN_PIN=PIN)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.env.pop("VSCREEN_URL", None)
        a.trace.clear()
        return a, b_url

    def close(self, srv):
        srv.shutdown()
        srv.server_close()

    def saved(self):
        return dict(x.split("=", 1) for x in self.cfg.read_text().splitlines())["VSCREEN_URL"]

    def test_a_new_address_the_phone_named_before_is_found_and_kept(self):
        a, b_url = self.joined()
        self.assertEqual([f"{'main'} {a.ways.split()[1]} {PIN}", f"{a.url} lan", f"{b_url} lan"], (self.cfg.parent / "ways").read_text().splitlines())
        self.assertEqual(0, self.cli("guide").returncode)
        self.assertEqual(["challenge", "/v2/run"], a.trace)  # verified first; the list is the current one
        self.close(a)
        b = self.elsewhere("127.0.0.3")
        b.ways = ways_text(b.url)
        p = self.cli("guide")
        self.assertEqual((0, "ok\n"), (p.returncode, p.stdout), p.stderr)
        self.assertIn(f"the phone was found at {b.url} (lan) and verified", p.stderr)
        self.assertEqual(["challenge", "/v2/run", "ways"], b.trace)
        self.assertEqual(b.url, self.saved())
        self.assertEqual([f"{b.url} lan"], (self.cfg.parent / "ways").read_text().splitlines()[1:])
        p = self.cli("guide")
        self.assertEqual((0, ""), (p.returncode, p.stderr))

    def gateway(self, host):
        """This machine's default gateway, as Windows prints it (the CLI asks route.exe first)."""
        tools = self.root / "tools"
        tools.mkdir(exist_ok=True)
        exe = tools / "route.exe"
        exe.write_text("#!/bin/sh\nprintf '  Network Destination        Netmask          Gateway       Interface  Metric\\r\\n"
                       f"          0.0.0.0          0.0.0.0      {host}     127.0.0.1     50\\r\\n'\n")
        exe.chmod(0o755)
        self.env["PATH"] = f"{tools}:{os.environ['PATH']}"

    def test_the_phones_hotspot_is_found_as_the_gateway(self):
        a, _ = self.joined()
        self.close(a)
        b = self.elsewhere("127.0.0.8")  # an address the phone never named
        b.ways = ways_text(b.url)
        self.gateway("127.0.0.8")
        p = self.cli("guide")
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertIn(f"the phone was found at {b.url}", p.stderr)
        self.assertEqual(["challenge", "/v2/run", "ways"], b.trace)
        self.assertEqual(b.url, self.saved())

    def test_another_gateway_learns_nothing(self):
        a, _ = self.joined()
        self.close(a)
        router = self.elsewhere("127.0.0.8", token="someone-else", key="router")
        self.gateway("127.0.0.8")
        self.assertEqual(3, self.cli("guide").returncode)
        self.assertEqual([], router.trace)

    def in_network(self, url, key=None, false_proof=False):
        """A phone that hears the question asked to the whole network, as LanFinder.kt does."""
        key = key or sha(TOKEN.encode())
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("239.255.76.86", 18766))
        s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton("239.255.76.86") + socket.inet_aton("127.0.0.1"))
        s.settimeout(0.2)
        heard, stop = [], threading.Event()

        def serve():
            while not stop.is_set():
                try:
                    d, peer = s.recvfrom(600)
                except OSError:
                    continue
                name = d[2:].split(b"\0")[0].decode()
                heard.append(name)
                tag, ts, nonce, sign = name.split(".")
                if sign != check_hash(key, ts, nonce, "find", key):
                    continue
                proof = "0" * 64 if false_proof else check_hash(key, nonce, "found", url, key)
                with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as out:
                    out.bind(("127.0.0.1", 0))
                    out.sendto(b"\0\3\0\1" + f"{proof} {url}\n".encode(), peer)

        t = threading.Thread(target=serve, daemon=True)
        t.start()
        self.addCleanup(s.close)
        self.addCleanup(t.join, 2)
        self.addCleanup(stop.set)
        return heard

    def test_a_network_nobody_knew_is_asked_once_and_the_phone_answers(self):
        a, _ = self.joined()
        self.close(a)
        b = self.elsewhere("127.0.0.9")
        b.ways = ways_text(b.url)
        self.gateway("127.0.0.10")  # the router, which is not the phone
        heard = self.in_network(b.url)
        p = self.cli("guide")
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertIn(f"the phone was found at {b.url}", p.stderr)
        self.assertEqual(b.url, self.saved())
        self.assertNotIn(TOKEN, "".join(heard))

    def test_an_answer_without_proof_leads_nowhere(self):
        a, _ = self.joined()
        self.close(a)
        trap = self.elsewhere("127.0.0.9", token="someone-else")
        self.gateway("127.0.0.10")
        self.in_network(trap.url, false_proof=True)
        self.assertEqual(3, self.cli("guide").returncode)
        self.assertEqual([], trap.trace)

    def test_one_silent_address_does_not_hold_up_the_others(self):
        a, b_url = self.joined()
        self.close(a)
        b = self.elsewhere("127.0.0.3")
        with unanswered_phone() as silent:
            f = self.cfg.parent / "ways"
            f.write_text(f.read_text() + f"{silent} lan\n")
            t0 = time.monotonic()
            self.assertEqual(0, self.cli("guide").returncode)
            self.assertLess(time.monotonic() - t0, 2.5)
        self.assertIn("/v2/run", b.trace)

    def test_what_came_over_tailscale_knows_the_phone_in_the_local_network_too(self):
        a = self.elsewhere("127.0.0.2", key=None)
        self.port = a.server_port
        b = self.elsewhere("127.0.0.3")
        a.ways = b.ways = ways_of((a.url, "tailscale"), (b.url, "lan"))
        self.assertEqual(0, self.install(TOKEN, str(self.bin), VSCREEN_URL=a.url).returncode)
        del self.env["VSCREEN_URL"]
        self.close(a)
        p = self.cli("guide")
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertEqual(b.url, self.saved())
        self.assertIn(f"VSCREEN_PIN={PIN}\n", self.cfg.read_text())

    def test_a_stranger_at_the_old_address_gets_no_command(self):
        for key, code, seen in (("other", "BAD_KEY", []), (None, "BAD_TOKEN", ["stranger"])):
            with self.subTest(code):
                a, _ = self.joined(key=key and "phone")
                self.close(a)
                other = self.elsewhere("127.0.0.2", token="someone-else", key=key)
                p = self.cli("type", "my private words")
                self.assertEqual(3, p.returncode)
                self.assertIn(code, p.stderr)
                self.assertIn("the command was not sent", p.stderr)
                self.assertIn("vscreen move", p.stderr)
                self.assertEqual(seen, other.trace)
                # And the phone is still found where it is now.
                b = self.elsewhere("127.0.0.3")
                self.assertEqual(0, self.cli("guide").returncode)
                self.assertIn("/v2/run", b.trace)
                self.assertNotIn("/v2/run", other.trace)
                self.close(other)
                self.close(b)

    def test_a_service_that_is_off_is_told_from_a_phone_that_is_gone(self):
        a, _ = self.joined()
        self.close(a)
        s = socket.create_server(("127.0.0.2", self.port))
        self.addCleanup(s.close)

        def hang_up():  # as the Gate does where only the app has the key
            with contextlib.suppress(OSError):
                while True:
                    s.accept()[0].close()

        threading.Thread(target=hang_up, daemon=True).start()
        p = self.cli("guide")
        self.assertEqual(3, p.returncode)
        self.assertIn("took the connection but did not answer", p.stderr)

    def test_a_device_that_passes_the_question_on_is_refused(self):
        """Where the address itself is not encrypted, as over Tailscale: there the answer names the address."""
        a, b_url = self.joined(key=None)
        self.close(a)
        relay = self.elsewhere("127.0.0.2", key=None)
        relay.here = "127.0.0.9"  # the answer of the real phone, which was asked at its own address
        p = self.cli("guide")
        self.assertEqual(3, p.returncode, p.stdout)
        self.assertEqual(["challenge"], relay.trace)
        p = self.cli("move", relay.url)
        self.assertEqual(3, p.returncode, p.stdout)
        self.assertIn("ask the user to copy it again", p.stderr)
        self.assertEqual(a.url, self.saved())

    def test_move_takes_the_address_only_from_the_phone_itself(self):
        a, _ = self.joined()
        self.close(a)
        stranger = self.elsewhere("127.0.0.4", token="someone-else", key=None)
        new = self.elsewhere("127.0.0.5")
        new.ways = ways_text(new.url)
        p = self.cli("move", stranger.url, new.url)
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertIn(f"Its address is now {new.url}", p.stdout)
        self.assertEqual(new.url, self.saved())
        self.assertIn(f"{new.url} lan", (self.cfg.parent / "ways").read_text())
        self.assertEqual(0, self.cli("guide").returncode)
        self.assertEqual(["stranger"], stranger.trace)
        for bad in ("http://evil.example:18765", "ftp://127.0.0.5:1", "http://192.168.1.7:18765", "127.0.0.5;id", "http://127.0.0.5:1/x"):
            self.assertEqual(2, self.cli("move", bad).returncode, bad)
        self.assertEqual(0o600, self.cfg.stat().st_mode & 0o777)

    def test_an_address_the_phone_does_not_know_itself_by_still_works(self):
        """A forwarded port or a name: the phone proves its token there, though it knows itself by another address."""
        a = self.elsewhere("127.0.0.6", key=None)
        a.here = "10.0.2.15"
        p = self.install(TOKEN, str(self.bin), VSCREEN_URL=a.url)
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertEqual(0, self.cli("guide", VSCREEN_URL=a.url).returncode)

    def test_an_address_set_by_the_caller_is_not_rewritten(self):
        a, b_url = self.joined()
        self.close(a)
        self.elsewhere("127.0.0.3")
        p = self.cli("guide", VSCREEN_URL=a.url)
        self.assertEqual(0, p.returncode, p.stderr)
        self.assertIn("VSCREEN_URL sets the address", p.stderr)
        self.assertEqual(a.url, self.saved())


if __name__ == "__main__":
    unittest.main()
