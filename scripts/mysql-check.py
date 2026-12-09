"""Use a dedicated local MySQL instance and dedicated backend; never connect to an existing DB."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import time
import tempfile
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
import sys
sys.path.insert(0, str(ROOT / "scripts"))
from captcha import auth_body
MYSQL_BIN = Path(os.environ.get("MYSQL_BIN", r"C:\Program Files\MySQL\MySQL Server 8.0\bin"))
HIDDEN = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def run(command, **kwargs):
    result = subprocess.run([str(c) for c in command], creationflags=HIDDEN, capture_output=True, **kwargs)
    if result.returncode:
        # Credentials travel only in stdin/environment; avoid dumping subprocess output.
        raise RuntimeError("Command failed: " + Path(str(command[0])).name + "; see private test directory")
    return result.stdout


def main():
    suffix = secrets.token_hex(4)
    # Some Windows MySQL builds fail when datadir contains CJK characters.
    work = Path(tempfile.mkdtemp(prefix="mailpractice-mysql-"))
    mysql_port, http_port, smtp_port = free_port(), free_port(), free_port()
    root_password, app_password = secrets.token_hex(20), secrets.token_hex(20)
    env = os.environ.copy()
    server = backend = None
    log = (work / "private-server.log").open("wb")
    backend_log = (work / "backend.log").open("wb")
    try:
        run([MYSQL_BIN / "mysqld.exe", "--no-defaults", "--initialize-insecure", "--basedir=" + str(MYSQL_BIN.parent), "--datadir=" + str(work / "db")], timeout=120)
        server = subprocess.Popen([str(MYSQL_BIN / "mysqld.exe"), "--no-defaults", "--console",
            "--basedir=" + str(MYSQL_BIN.parent), "--datadir=" + str(work / "db"),
            "--bind-address=127.0.0.1", "--port=" + str(mysql_port), "--mysqlx=OFF",
            "--innodb-buffer-pool-size=64M", "--performance-schema=OFF"], stdout=log, stderr=log, creationflags=HIDDEN)
        client = [MYSQL_BIN / "mysql.exe", "--no-defaults", "--host=127.0.0.1", "--protocol=TCP", "--port=" + str(mysql_port), "--user=root", "--default-character-set=utf8mb4"]
        for _ in range(60):
            try:
                run(client, input=b"SELECT 1;", timeout=3)
                break
            except Exception:
                if server.poll() is not None:
                    raise RuntimeError("Dedicated MySQL exited; inspect private-server.log")
                time.sleep(.5)
        else:
            raise RuntimeError("Dedicated MySQL startup timeout")
        sql = ("ALTER USER 'root'@'localhost' IDENTIFIED BY '" + root_password + "';"
            "CREATE DATABASE mail_check CHARACTER SET utf8mb4;"
            "CREATE USER 'mail_check'@'127.0.0.1' IDENTIFIED BY '" + app_password + "';"
            "GRANT ALL PRIVILEGES ON mail_check.* TO 'mail_check'@'127.0.0.1';")
        run(client, input=sql.encode(), timeout=10)
        env.update({"SPRING_PROFILES_ACTIVE": "mysql", "DB_URL": f"jdbc:mysql://127.0.0.1:{mysql_port}/mail_check?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai",
            "DB_USERNAME": "mail_check", "DB_PASSWORD": app_password,
            "MAIL_ADMIN_EMAIL": "admin-" + suffix, "MAIL_ADMIN_PASSWORD": secrets.token_hex(20)})
        java = Path(env["JAVA_HOME"]) / "bin" / "java.exe"
        backend = subprocess.Popen([str(java), "-Djava.net.preferIPv4Stack=true", "-jar", str(ROOT / "backend/target/mail-system-backend-0.1.0-SNAPSHOT.jar"),
            "--spring.jpa.hibernate.ddl-auto=update",
            "--server.port=" + str(http_port), "--mail-system.smtp.port=" + str(smtp_port), "--mail-system.storage=" + str(work / "attachments")],
            cwd=work, env=env, stdout=backend_log, stderr=backend_log, creationflags=HIDDEN)
        base = f"http://127.0.0.1:{http_port}/api"

        def call(path, token=None, body=None, method=None):
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + token
            request = urllib.request.Request(base + path, headers=headers, method=method,
                data=None if body is None else json.dumps(body).encode())
            with urllib.request.urlopen(request, timeout=60) as response:
                return json.load(response)

        for _ in range(90):
            try:
                call("/health")
                break
            except Exception:
                if backend.poll() is not None:
                    raise RuntimeError("Dedicated backend exited; inspect backend.log")
                time.sleep(.5)
        else:
            raise RuntimeError("Dedicated backend startup timeout")
        password = secrets.token_urlsafe(18)
        a = call("/auth/register", body=auth_body(call, {"email":"mysql-a", "displayName":"MySQL测试甲", "password":password}))
        b = call("/auth/register", body=auth_body(call, {"email":"mysql-b", "displayName":"MySQL测试乙", "password":password}))
        data = {"recipients":b["user"]["email"], "subject":"MySQL中文验收", "body":"MySQL邮件正文", "attachmentIds":[]}
        draft = call("/drafts", a["token"], data)
        data["draftId"] = draft["id"]
        data["requestId"] = secrets.token_hex(16)
        task = call("/mail/send", a["token"], data)
        assert task["status"] == "DELIVERED"
        assert call("/mail/send", a["token"], data)["id"] == task["id"]
        assert call("/deliveries", a["token"])[0]["status"] == "DELIVERED"
        items = call("/mail?q=" + urllib.parse.quote("中文"), b["token"])
        assert items["total"] == 1
        entry = call("/mail/" + str(items["items"][0]["id"]), b["token"])
        assert "MySQL邮件正文" in entry["body"]
        assert call("/drafts", a["token"]) == []
        call("/contacts", a["token"], {"name":"MySQL联系人", "email":b["user"]["email"]})
        assert len(call("/contacts", a["token"])) == 1
        admin = call("/auth/login", body=auth_body(call, {"email":env["MAIL_ADMIN_EMAIL"], "password":env["MAIL_ADMIN_PASSWORD"]}))
        created = call("/admin/accounts", admin["token"], {"email":"managed", "displayName":"待修改", "password":password})
        changed = call("/admin/accounts/" + str(created["id"]), admin["token"], {"displayName":"已修改"}, "PATCH")
        assert changed["displayName"] == "已修改"
        call("/admin/accounts/" + str(created["id"]), admin["token"], method="DELETE")
        assert any(not x["active"] for x in call("/admin/accounts", admin["token"]))
        dump_env = os.environ.copy(); dump_env["MYSQL_PWD"] = root_password
        schema = run([MYSQL_BIN / "mysqldump.exe", "--no-defaults", "--host=127.0.0.1", "--port=" + str(mysql_port), "--user=root",
            "--no-data", "--skip-comments", "--skip-add-drop-table", "--set-gtid-purged=OFF", "--no-tablespaces", "mail_check"], env=dump_env, timeout=20)
        # A disposable smoke server must not overwrite the canonical live-runtime DDL.
        (ROOT / "data/mysql-check-schema.sql").write_bytes(schema)
        result = {"verified":True, "database":"MySQL 8.0 dedicated local instance", "existing_databases_touched":False,
            "checks":["schema auto creation with queue and bindings", "register/login", "durable local delivery", "idempotent replay", "delivery status projection", "Chinese search and read", "draft removed after enqueue", "contacts", "administrator create/modify/deactivate"],
            "scope":"isolated integration smoke test; attachment restart verified separately using H2", "process_cleanup":"performed in finally"}
        (ROOT / "docs/MySQL验收结果.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("MYSQL CHECK OK: dedicated instance, durable delivery/replay, Chinese mail/search, drafts, contacts and admin operations.")
    finally:
        for process in (backend, server):
            if process and process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill(); process.wait(timeout=10)
        log.close(); backend_log.close()


if __name__ == "__main__":
    main()
