"""Service/network checks and isolated backup recovery; no real external mail."""
import hashlib
import json
from pathlib import Path
import secrets
import socket
import ssl
import subprocess
import sys


def sql(statement):
    result = subprocess.run(["mysql", "--protocol=socket", "--batch", "--skip-column-names"],
                            input=statement.encode(), capture_output=True)
    if result.returncode:
        raise RuntimeError("Cloud verification SQL failed (details withheld)")
    return result.stdout


checks = {}
for host, port in [("smtp.qq.com", 465), ("imap.qq.com", 993)]:
    try:
        with socket.create_connection((host, port), 10) as connection:
            with ssl.create_default_context().wrap_socket(connection, server_hostname=host) as secure:
                checks[host] = {"port": port, "tls": secure.version(), "certificate_verified": True}
    except (OSError, ssl.SSLError) as error:
        checks[host] = {"port": port, "error_type": type(error).__name__}

backup = sorted(Path("/var/backups/jianxin").iterdir())[-1]
destination = "jianxin_verify_" + secrets.token_hex(6)
sql("CREATE DATABASE " + destination + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;")
try:
    sql("USE " + destination + ";\n" + (backup / "jianxin.sql").read_text(encoding="utf-8"))
    tables = sql("SHOW TABLES FROM jianxin;").decode().strip().splitlines()
    assert len(tables) == 10
    for table in tables:
        assert table.replace("_", "").isalnum()
        key = "token_hash" if table == "login_sessions" else "id"
        def digest(database):
            statement = "SET time_zone='+00:00'; SELECT * FROM " + database + "." + table + " ORDER BY " + key + ";"
            return hashlib.sha256(sql(statement)).digest()
        assert digest("jianxin") == digest(destination), "Backup table digest mismatch"
    live_files = [file for file in Path("/opt/jianxin/data").rglob("*") if file.is_file()]
    for file in live_files:
        copy = backup / "data" / file.relative_to("/opt/jianxin/data")
        assert hashlib.sha256(file.read_bytes()).digest() == hashlib.sha256(copy.read_bytes()).digest()
    checks["backup_restore"] = {"tables_equal": tables, "data_files_equal": len(live_files),
                                 "backup": str(backup), "isolated_database_dropped_after_check": True}
finally:
    sql("DROP DATABASE " + destination + ";")

checks["services"] = {name: subprocess.check_output(["systemctl", "is-active", name], text=True).strip()
                      for name in ["jianxin", "nginx", "mysql"]}
checks["external_bindings"] = int(sql("SELECT COUNT(*) FROM jianxin.mailbox_bindings;").strip())
checks["local_user_data_imported"] = False
checks["external_test_messages_sent"] = False
Path(sys.argv[1]).write_text(json.dumps(checks, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("CLOUD VERIFIED: service state, 10-table backup recovery, data files/key; QQ TLS results recorded, no account authentication.")
