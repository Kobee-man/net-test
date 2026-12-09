"""Manage only this workspace's private, persistent MySQL instance. Never use an existing server."""
import argparse
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / "data/mysql-runtime.json"
BIN = Path(os.environ.get("MYSQL_BIN", r"C:\Program Files\MySQL\MySQL Server 8.0\bin"))
HIDDEN = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


def private_directory(path):
    path.mkdir(parents=True, exist_ok=True)
    if os.name == "nt":
        who = subprocess.check_output(["whoami"], creationflags=HIDDEN, text=True).strip()
        subprocess.run(["icacls", str(path), "/inheritance:r", "/grant:r", who + ":(OI)(CI)F"],
                       creationflags=HIDDEN, capture_output=True, check=True)
    else:
        path.chmod(0o700)


def load():
    config = json.loads(CONFIG.read_text(encoding="utf-8-sig"))
    if Path(config["workspace"]).resolve() != ROOT:
        raise RuntimeError("MySQL configuration belongs to another workspace")
    return config


def client(config, sql, root=False):
    env = os.environ.copy()
    env["MYSQL_PWD"] = config["root_password" if root else "password"]
    args = [str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1", "--protocol=TCP",
            "--port=" + str(config["port"]), "--user=" + ("root" if root else config["username"]),
            "--default-character-set=utf8mb4", "--batch", "--skip-column-names"]
    if not root:
        args.append(config["database"])
    result = subprocess.run(args, input=sql.encode("utf-8"), capture_output=True, env=env,
                            creationflags=HIDDEN, timeout=60)
    if result.returncode:
        # mysql can echo submitted SQL; keep it out of the chat.
        error = Path(config["home"]) / "private-client-error.log"
        error.write_bytes(result.stderr)
        raise RuntimeError("MySQL operation failed; inspect the private client log")
    return result.stdout.decode("utf-8").strip()


def healthy(config):
    try:
        value = client(config, "SELECT @@datadir, DATABASE();")
        data_dir, database = value.split("\t")
        return Path(data_dir).resolve() == Path(config["datadir"]).resolve() and database == config["database"]
    except Exception:
        return False


def start(config):
    if healthy(config):
        print("Project MySQL ready on 127.0.0.1:" + str(config["port"]))
        return
    # Never stop a process just because it occupies the selected port.
    with socket.socket() as probe:
        if probe.connect_ex(("127.0.0.1", config["port"])) == 0:
            raise RuntimeError("MySQL port is occupied by an unverified server")
    home = Path(config["home"])
    with (home / "server.log").open("ab") as log:
        process = subprocess.Popen([str(BIN / "mysqld.exe"), "--defaults-file=" + str(home / "my.ini"), "--console"],
                                   stdout=log, stderr=log, creationflags=HIDDEN)
    (home / "process.json").write_text(json.dumps({"pid": process.pid}), encoding="utf-8")
    for _ in range(90):
        if healthy(config):
            print("Project MySQL ready on 127.0.0.1:" + str(config["port"]))
            return
        if process.poll() is not None:
            raise RuntimeError("Project MySQL exited; inspect private server.log")
        time.sleep(.5)
    raise RuntimeError("Project MySQL readiness timeout")


def initialize():
    if CONFIG.exists():
        raise RuntimeError("Persistent MySQL already configured; use start")
    # Windows MySQL must use an ASCII datadir in this environment.
    home = Path(os.environ.get("LOCALAPPDATA", str(ROOT / "data"))) / "MailPractice" / ("mysql-" + uuid.uuid4().hex[:12])
    if not str(home).isascii():
        raise RuntimeError("Set LOCALAPPDATA to a persistent ASCII directory before initialization")
    private_directory(home)
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0)); port = probe.getsockname()[1]
    config = {"workspace": str(ROOT), "home": str(home), "datadir": str(home / "db"), "port": port,
              "database": "mail_system", "username": "mail_app", "password": secrets.token_hex(24),
              "root_password": secrets.token_hex(24)}
    # Persist recovery information before initialization; no overwrite on retry.
    CONFIG.parent.mkdir(parents=True, exist_ok=True)
    CONFIG.write_text(json.dumps(config, indent=2), encoding="utf-8")
    if os.name == "nt":
        who = subprocess.check_output(["whoami"], creationflags=HIDDEN, text=True).strip()
        subprocess.run(["icacls", str(CONFIG), "/inheritance:r", "/grant:r", who + ":F"],
                       creationflags=HIDDEN, capture_output=True, check=True)
    else:
        CONFIG.chmod(0o600)
    ini = ("[mysqld]\n" + "basedir=" + BIN.parent.as_posix() + "\n" + "datadir=" + Path(config["datadir"]).as_posix() + "\n"
           + "bind-address=127.0.0.1\nport=" + str(port) + "\nmysqlx=OFF\n"
           + "character-set-server=utf8mb4\ncollation-server=utf8mb4_0900_bin\ndefault-time-zone=+00:00\n"
           + "innodb-buffer-pool-size=128M\nmax-connections=40\nmax-allowed-packet=64M\n"
           + "innodb-flush-log-at-trx-commit=1\nperformance-schema=ON\n")
    (home / "my.ini").write_text(ini, encoding="utf-8")
    result = subprocess.run([str(BIN / "mysqld.exe"), "--no-defaults", "--initialize-insecure",
                             "--basedir=" + str(BIN.parent), "--datadir=" + config["datadir"]],
                            capture_output=True, creationflags=HIDDEN, timeout=120)
    if result.returncode:
        (home / "initialize.log").write_bytes(result.stdout + result.stderr)
        raise RuntimeError("Initialization failed; recovery config retained")
    with (home / "server.log").open("ab") as log:
        process = subprocess.Popen([str(BIN / "mysqld.exe"), "--defaults-file=" + str(home / "my.ini"), "--console"],
                                   stdout=log, stderr=log, creationflags=HIDDEN)
    (home / "process.json").write_text(json.dumps({"pid": process.pid}), encoding="utf-8")
    initial = dict(config); initial["root_password"] = ""
    for _ in range(90):
        try:
            client(initial, "SELECT 1;", root=True); break
        except Exception:
            if process.poll() is not None:
                raise RuntimeError("MySQL initialization process exited")
            time.sleep(.5)
    else:
        raise RuntimeError("MySQL initialization readiness timeout")
    sql = ("ALTER USER 'root'@'localhost' IDENTIFIED BY '" + config["root_password"] + "';"
           "CREATE DATABASE mail_system CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;"
           "CREATE USER 'mail_app'@'127.0.0.1' IDENTIFIED BY '" + config["password"] + "';"
           "GRANT SELECT,INSERT,UPDATE,DELETE ON mail_system.* TO 'mail_app'@'127.0.0.1';")
    client(initial, sql, root=True)
    import re
    schema=(ROOT / "docs/mysql-schema.sql").read_text(encoding="utf-8-sig")
    schema=re.sub(r" AUTO_INCREMENT=\d+", "", schema.replace("utf8mb4_0900_ai_ci","utf8mb4_0900_bin"))
    client(config,"USE mail_system;\n"+schema,root=True)
    if not healthy(config):
        raise RuntimeError("MySQL setup health verification failed")
    print("Initialized private persistent MySQL on 127.0.0.1:" + str(port))


def backup(config):
    if (ROOT / "data/processes.json").exists():
        raise RuntimeError("Stop the application before backing up the database and attachment files together")
    from datetime import datetime
    work = ROOT / "data/mysql-backups" / datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    private_directory(work)
    env = os.environ.copy(); env["MYSQL_PWD"] = config["root_password"]
    with (work / "mail_system.sql").open("wb") as output:
        result = subprocess.run([str(BIN / "mysqldump.exe"), "--no-defaults", "--host=127.0.0.1", "--port=" + str(config["port"]),
                                 "--user=root", "--single-transaction", "--hex-blob", "--set-gtid-purged=OFF", "--no-tablespaces",
                                 "--default-character-set=utf8mb4", "mail_system"], env=env, stdout=output, stderr=subprocess.PIPE,
                                creationflags=HIDDEN, timeout=120)
    if result.returncode:
        raise RuntimeError("Database dump failed")
    import shutil
    shutil.copytree(ROOT / "backend/data/attachments", work / "attachments")
    shutil.copy2(ROOT / "backend/data/mail-secret.key", work / "mail-secret.key")
    shutil.copy2(CONFIG, work / "mysql-runtime.json")
    shutil.copy2(Path(config["home"]) / "my.ini", work / "my.ini")
    print("MySQL + attachments + encryption key backup: " + str(work))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(); parser.add_argument("action", choices=["init", "start", "status", "stop", "backup"])
    action = parser.parse_args().action
    if action == "init":
        initialize()
    else:
        config = load()
        if action == "start": start(config)
        elif action == "status":
            if not healthy(config): raise SystemExit("Project MySQL unavailable")
            print("Project MySQL verified on 127.0.0.1:" + str(config["port"]))
        elif action == "backup": backup(config)
        elif action == "stop":
            if not healthy(config): raise SystemExit("Refusing shutdown: project MySQL identity not verified")
            client(config, "SHUTDOWN;", root=True)
            print("Stopped verified project MySQL")
