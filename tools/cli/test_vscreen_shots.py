"""Run the exact shipped POSIX CLI against an isolated, signed localhost fixture."""
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import threading
import unittest
from urllib.parse import parse_qs, urlsplit


SOURCE = Path(__file__).resolve().parents[2] / "app/src/main/assets/cli/vscreen.sh"
VERSION = "fixture-en"
TOKEN = "avs_fixture_local_fixture_key"
KEY = hashlib.sha256(b"local_fixture_key").hexdigest()


def proof(*segments):
    return hashlib.sha256("\n".join(segments).encode()).hexdigest()


class Fixture(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, data, headers=None, signed=False):
        self.send_response(200)
        if signed:
            nonce = self.headers["X-VScreen-Nonce"]
            self.send_header("X-VScreen-Proof", proof(KEY, nonce, "resp", hashlib.sha256(data).hexdigest(), KEY))
            self.send_header("X-VScreen-Version", VERSION)
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def replayed(self):
        """As the app does: a nonce counts once."""
        nonce = self.headers["X-VScreen-Nonce"]
        if nonce is None or (nonce not in self.server.nonces and re.fullmatch("[0-9a-f]{24}", nonce)):
            self.server.nonces.add(nonce)
            return False
        self.send_error(403, "REPLAYED")
        return True

    def do_GET(self):
        if self.replayed():
            return
        target = urlsplit(self.path)
        if target.path == "/v2/ping":
            nonce = parse_qs(target.query).get("n", [None])[0]
            self.reply(b'{"app":"agent-vscreen","pid":1}' if nonce is None else
                       ('{"app":"agent-vscreen","pid":1,"you":"%s"}' % proof(KEY, nonce, "ping", KEY)).encode())
        elif target.path == "/cli":
            self.reply(self.server.script)
        elif target.path in ("/skill", "/memory"):
            self.reply(b"fixture")
        elif target.path.startswith("/v2/shot/vscreen_") and target.path.endswith(".jpg"):
            self.reply(b"fixture-jpeg-bytes", signed=True)
        else:
            self.send_error(404)

    def do_POST(self):
        if self.replayed():
            return
        target = urlsplit(self.path)
        if target.path != "/v2/run":
            self.send_error(404)
            return
        args = [bytes.fromhex(x).decode() for x in self.rfile.read(int(self.headers["Content-Length"])).decode().splitlines()]
        action = args[0]
        self.server.args = args
        if action == "look":
            name = "vscreen_%s.jpg" % args[1]
            self.reply(("%s/v2/shot/%s\n" % (self.server.url, name)).encode(),
                       {"X-VScreen-Exit": "0", "X-VScreen-Images": name}, signed=True)
        else:
            headers = {} if "no_exit" in args else {"X-VScreen-Exit": "1" if "fail" in args else "0"}
            self.reply(("fixture_%s\n" % action).encode(), headers, signed=True)


class CliShotsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
        cls.server.nonces, cls.server.args = set(), []
        cls.server.url = "http://127.0.0.1:%d" % cls.server.server_port
        template = re.sub(r"«([^«»|]*)\|([^«»]*)»", r"\2", SOURCE.read_text())
        cls.server.script = template.replace("@@PORT@@", str(cls.server.server_port)).replace("@@VERSION@@", VERSION).encode()
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.home = self.root / "home"
        self.home.mkdir()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.bootstrap = self.root / "bootstrap"
        self.bootstrap.write_bytes(self.server.script)
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("VSCREEN_")}
        self.env.update(HOME=str(self.home), XDG_CONFIG_HOME=str(self.home / ".config"),
                        TMPDIR=str(self.root), VSCREEN_URL=self.server.url, VSCREEN_NO_UPDATE="1")
        install = subprocess.run(
            ["sh", str(self.bootstrap), "install", TOKEN, str(self.bin)],
            env=self.env, capture_output=True, text=True, timeout=15,
        )
        self.assertEqual(install.returncode, 0, install.stdout + install.stderr)
        self.assertIn("Connected:", install.stdout)

    def cli(self, session, *args, exit_code=0, **env):
        result = subprocess.run(
            [str(self.bin / "vscreen"), *args],
            env=dict(self.env, VSCREEN_SESSION=session, **env), capture_output=True, text=True, timeout=15,
        )
        self.assertEqual(result.returncode, exit_code, result.stdout + result.stderr)
        return result.stdout.strip()

    def test_every_argument_arrives_as_given(self):
        for args in (["act", "tap 1"], ["act", ""], ["act", "tap \"a'b\" \\ $HOME `x` *; [1] {2} ~ ! ? & | < > ( ) ^"],
                     ["act", "输入 你好，世界", "é ñ 🙂"], ["act", "line 1\nline 2\n", "\ttab"], ["act", "x" * 500], ["act", "-n", "%s\\n"]):
            self.cli("args", *args)
            self.assertEqual([a.replace("\x00", "") for a in self.server.args], args)  # 00 stands for an empty one

    def test_a_command_starts_few_programs(self):
        """On a phone each costs 5 to 10 ms, and every command pays."""
        shims, log = self.root / "shims", self.root / "programs"
        shims.mkdir()
        for name in ("sed cut sha256sum od tr head awk date mktemp curl mkdir cp mv rm ls tail tee kill pkill sleep cat grep".split()):
            real = shutil.which(name)
            if real:
                (shims / name).write_text('#!/bin/sh\necho %s >> "%s"\nexec %s "$@"\n' % (name, log, real))
                (shims / name).chmod(0o755)
        path = "%s:%s" % (shims, os.environ["PATH"])
        self.cli("default", "act", "tap 1", PATH=path)
        log.write_text("")
        self.cli("default", "act", "tap 1", PATH=path)
        used = [x for x in log.read_text().split() if x != "sleep"]
        self.assertLessEqual(len(used), 16, used)

    def test_fail_and_success_only_affect_own_session(self):
        a = Path(self.cli("A", "look", "a"))
        b = Path(self.cli("B", "look", "b"))
        self.assertTrue(a.is_file() and b.is_file())
        self.assertEqual(self.cli("A", "--shot-dir"), str(a.parent))
        self.assertEqual(self.cli("B", "--shot-dir"), str(b.parent))
        old_a_output = (a.parent / "last.txt").read_text()
        self.assertIn(str(a), old_a_output)
        self.cli("B", "done", "fail", exit_code=1)
        self.cli("B", "release", "no_exit")
        self.assertTrue(a.is_file() and b.is_file())
        self.cli("B", "release")
        self.assertTrue(a.is_file())
        self.assertFalse(b.exists())
        self.assertEqual((a.parent / "last.txt").read_text(), old_a_output)
        self.cli("A", "done")
        self.assertFalse(a.exists())

    def test_custom_root_prunes_only_own_files_and_preserves_legacy(self):
        custom = self.root / r"my cache & pipe| back\slash"
        custom.mkdir()
        legacy = custom / "vscreen_legacy.jpg"
        legacy.write_bytes(b"legacy")
        (custom / "last.txt").write_text("legacy")
        env = dict(VSCREEN_SHOT_DIR=str(custom), VSCREEN_SHOT_KEEP="001")
        a = Path(self.cli("A", "look", "a", **env))
        b = Path(self.cli("B", "look", "b", **env))
        # Make the ordering deterministic even on filesystems with coarse timestamps.
        os.utime(a, (1, 1))
        c = Path(self.cli("A", "look", "c", **env))
        self.assertEqual(c, Path(self.cli("A", "--shot-dir", **env)) / c.name)
        self.assertTrue(b.is_file() and c.is_file())
        self.assertFalse(a.exists())
        self.cli("A", "done", **env)
        self.assertTrue(legacy.is_file())
        self.assertEqual((custom / "last.txt").read_text(), "legacy")

    def test_cache_key_is_connection_identity_and_normalized_session(self):
        base = self.cli("a/b", "--shot-dir")
        self.assertEqual(base, self.cli("a_b", "--shot-dir"))
        self.assertNotEqual(base, self.cli("a_b", "--shot-dir", VSCREEN_URL="http://127.0.0.1:1"))
        self.assertNotEqual(base, self.cli("a_b", "--shot-dir", VSCREEN_TOKEN="avs_fixture_other_test_key"))
        self.assertNotIn(TOKEN, base)
        uri = self.cli("A", "look", "without_download", VSCREEN_SHOTS="none")
        self.assertEqual(uri, f"{self.server.url}/v2/shot/vscreen_without_download.jpg")


    def test_local_path_lookup_without_signing_utilities(self):
        mini = self.root / "mini-path"
        mini.mkdir()
        for tool in ("sed", "head", "cut", "tr", "od"):
            (mini / tool).symlink_to(shutil.which(tool))
        env = dict(PATH=str(mini), VSCREEN_URL="http://fixture:shortpass@localhost:1122", VSCREEN_TOKEN=TOKEN)
        a = self.cli("A", "--shot-dir", **env)
        self.assertNotEqual(a, self.cli("B", "--shot-dir", **env))
        self.assertIn("/sessions/unsigned/", a)
        self.assertNotIn("shortpass", bytes.fromhex("".join(a.split("/unsigned/")[1].split("/")[:-1])).decode())
        self.assertFalse(Path(a).exists(), "path lookup must not create any files or contact the server")


if __name__ == "__main__":
    unittest.main()
