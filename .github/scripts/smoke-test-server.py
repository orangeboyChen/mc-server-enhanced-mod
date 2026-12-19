import os
from pathlib import Path
import signal
import subprocess
import sys
import time


def wait_for_startup(server, log_path):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        if server.poll() is not None:
            raise RuntimeError(f"NeoForge exited during startup with code {server.returncode}")

        log = log_path.read_text(errors="replace")
        if "[ServerEnhancedMod] Mod loaded successfully." in log and 'For help, type "help"' in log:
            return
        time.sleep(1)
    raise TimeoutError("NeoForge did not load the Mod and finish starting in 120 seconds")


def smoke_test(server_dir, minecraft_version):
    (server_dir / "eula.txt").write_text("eula=true\n")
    (server_dir / "server.properties").write_text(
        "server-ip=127.0.0.1\n"
        "online-mode=false\n"
        "level-type=minecraft:flat\n"
        "generate-structures=false\n"
        "view-distance=2\n"
        "simulation-distance=2\n"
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
                username = "CiSmokePlayer"
                subprocess.run(
                    ["node", str(Path(__file__).with_name("join-server.cjs")), minecraft_version, username],
                    check=True,
                    timeout=30,
                )
                if f"{username} joined the game" not in log_path.read_text(errors="replace"):
                    raise RuntimeError(f"NeoForge did not record {username} joining the game")
                print(f"NeoForge confirmed {username} joined the game.")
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
    smoke_test(Path(sys.argv[1]), sys.argv[2])
