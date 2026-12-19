import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import time
from urllib.error import URLError
from urllib.request import urlopen


def wait_for_players(server, log_path):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        if server.poll() is not None:
            raise RuntimeError(f"NeoForge exited during startup with code {server.returncode}")

        log = log_path.read_text(errors="replace")
        if "[ServerEnhancedMod] Mod loaded successfully." in log and 'For help, type "help"' in log:
            try:
                with urlopen("http://127.0.0.1:19225/players", timeout=2) as response:
                    players = json.load(response)
            except (URLError, TimeoutError):
                time.sleep(1)
                continue
            if players != {"count": 0, "players": []}:
                raise RuntimeError(f"Expected an empty player list, got {players!r}")
            return
        time.sleep(1)
    raise TimeoutError("NeoForge and the Mod's player endpoint did not become ready in 120 seconds")


def smoke_test(server_dir):
    (server_dir / "eula.txt").write_text("eula=true\n")
    (server_dir / "server.properties").write_text(
        "server-ip=127.0.0.1\n"
        "level-type=minecraft:flat\n"
        "generate-structures=false\n"
        "view-distance=2\n"
        "simulation-distance=2\n"
    )
    config_dir = server_dir / "config"
    config_dir.mkdir(exist_ok=True)
    (config_dir / "serverenhancedmod-server.toml").write_text("[prometheus]\nport=19225\n")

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
                wait_for_players(server, log_path)
                server.communicate("stop\n", timeout=30)
                if server.returncode != 0:
                    raise RuntimeError(f"NeoForge exited with code {server.returncode}")
            except Exception:
                if server.poll() is None:
                    os.killpg(server.pid, signal.SIGKILL)
                    server.wait()
                print(log_path.read_text(errors="replace"), file=sys.stderr)
                raise
    print("NeoForge loaded the packaged Mod and served the expected empty player list.")


if __name__ == "__main__":
    smoke_test(Path(sys.argv[1]))
