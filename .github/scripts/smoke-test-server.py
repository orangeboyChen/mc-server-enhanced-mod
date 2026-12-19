import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
from queue import Queue
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Thread
import time
from urllib.request import urlopen
from uuid import UUID


USERNAME = "CiSmokePlayer"
MOD_HTTP = "http://127.0.0.1:19225"


class DeathWebhook(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.notifications.put((self.path, self.headers.get("Authorization"), body))
        self.send_response(200)
        self.end_headers()


def wait_for_startup(server, log_path):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        if server.poll() is not None:
            raise RuntimeError(f"NeoForge exited during startup with code {server.returncode}")

        log = log_path.read_text(errors="replace")
        if all(marker in log for marker in (
            "[ServerEnhancedMod] Mod loaded successfully.",
            'For help, type "help"',
            "[ServerHttp] HTTP server started on port 19225",
        )):
            return
        time.sleep(1)
    raise TimeoutError("NeoForge did not load the Mod and finish starting in 120 seconds")


def verify_http_routes():
    wait_for_empty_player_list()
    with urlopen(f"{MOD_HTTP}/metrics", timeout=2) as response:
        if response.headers.get_content_type() != "text/plain":
            raise RuntimeError("Expected Prometheus text from /metrics")


def wait_for_empty_player_list():
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        with urlopen(f"{MOD_HTTP}/players", timeout=2) as response:
            if json.load(response) == {"count": 0, "players": []}:
                return
        time.sleep(0.1)
    raise RuntimeError("Expected the player endpoint to report an empty server")


def verify_player_and_webhook(minecraft_version, webhook):
    verify_http_routes()
    subprocess.run(
        ["node", str(Path(__file__).with_name("join-server.cjs")), minecraft_version, USERNAME, MOD_HTTP],
        check=True,
        timeout=75,
    )
    path, auth, body = webhook.notifications.get(timeout=10)
    if path != "/death" or auth != "Bearer e2e-token" or body != {"message": f"{USERNAME} was killed"}:
        raise RuntimeError(f"Unexpected death notification: {path} {body!r}")
    print("The test webhook received the player's death notification and authorization header.")
    wait_for_empty_player_list()
    print("The player endpoint returned to zero after the client disconnected.")


def start_server(server_dir, minecraft_version, webhook, world_name):
    (server_dir / "eula.txt").write_text("eula=true\n")
    (server_dir / "server.properties").write_text(
        "server-ip=127.0.0.1\n"
        "online-mode=false\n"
        f"level-name={world_name}\n"
        "level-type=minecraft:flat\n"
        "generate-structures=false\n"
        "view-distance=2\n"
        "simulation-distance=2\n"
    )
    profile_id = UUID(bytes=hashlib.md5(f"OfflinePlayer:{USERNAME}".encode()).digest(), version=3)
    (server_dir / "ops.json").write_text(json.dumps([{"uuid": str(profile_id), "name": USERNAME, "level": 4}]))
    config_dir = server_dir / "config"
    config_dir.mkdir(exist_ok=True)
    (config_dir / "serverenhancedmod-server.toml").write_text(
        f'[living-death-notification]\nurl="http://127.0.0.1:{webhook.server_port}/death"\n'
        'auth="Bearer e2e-token"\n\n[prometheus]\nport=19225\n'
    )
    log_path = server_dir / "smoke-test.log"
    with log_path.open("w") as log:
        with subprocess.Popen(
            ["bash", "run.sh", "nogui"],
            cwd=server_dir,
            stdin=subprocess.PIPE,
            stdout=log,
            stderr=subprocess.STDOUT,
            text=True,
            start_new_session=True,
        ) as server:
            try:
                wait_for_startup(server, log_path)
                verify_player_and_webhook(minecraft_version, webhook)
                if f"{USERNAME} joined the game" not in log_path.read_text(errors="replace"):
                    raise RuntimeError(f"NeoForge did not record {USERNAME} joining the game")
                print(f"NeoForge confirmed {USERNAME} joined the game.")
                server.communicate("stop\n", timeout=30)
                if server.returncode != 0:
                    raise RuntimeError(f"NeoForge exited with code {server.returncode}")
            except Exception:
                if server.poll() is None:
                    os.killpg(server.pid, signal.SIGKILL)
                    server.wait()
                print(log_path.read_text(errors="replace"), file=sys.stderr)
                raise
    print("NeoForge loaded the packaged Mod, finished startup, and shut down cleanly.")


if __name__ == "__main__":
    with ThreadingHTTPServer(("127.0.0.1", 0), DeathWebhook) as webhook:
        webhook.notifications = Queue()
        Thread(target=webhook.serve_forever, daemon=True).start()
        try:
            server_dir = Path(sys.argv[1])
            with TemporaryDirectory(prefix="e2e-world-", dir=server_dir) as world:
                start_server(server_dir, sys.argv[2], webhook, Path(world).name)
        finally:
            webhook.shutdown()
