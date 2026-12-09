"""Stop app first. Back up source, initialize empty destination, migrate and verify; no third-party mail."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from datetime import datetime
from zoneinfo import ZoneInfo
import importlib.util

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("mysql_runtime", ROOT / "scripts/mysql-runtime.py")
runtime = importlib.util.module_from_spec(spec); spec.loader.exec_module(runtime)


def main():
    if (ROOT / "data/processes.json").exists():
        raise RuntimeError("Stop app with scripts/stop.ps1 before migrating")
    config = runtime.load()
    if not runtime.healthy(config):
        raise RuntimeError("Project MySQL must be running")
    existing = runtime.client(config, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='mail_system';", root=True)
    if existing != "0":
        # An interrupted setup may have created the schema. Resume only if all nine tables are empty.
        names = runtime.client(config, "SELECT table_name FROM information_schema.tables WHERE table_schema='mail_system' ORDER BY table_name;", root=True).splitlines()
        allowed = {'mail_accounts','login_sessions','mail_messages','mailbox_entries','mail_attachments','mail_drafts','mail_contacts','delivery_jobs','mailbox_bindings'}
        if set(names) != allowed or any(runtime.client(config, "SELECT COUNT(*) FROM mail_system.`"+name+"`;", root=True) != "0" for name in names):
            raise RuntimeError("Destination contains data or unexpected tables; refusing migration or overwrite")
    stamp = datetime.now(ZoneInfo("Asia/Shanghai")).strftime("%Y%m%d-%H%M%S")
    backup = ROOT / "data" / ("migration-backup-" + stamp)
    runtime.private_directory(backup)
    source = ROOT / "backend/data"
    shutil.copytree(source, backup / "backend-data")
    shutil.copy2(ROOT / "data/mysql-runtime.json", backup / "mysql-runtime.json")
    source_hash = hashlib.sha256((source / "maildb.mv.db").read_bytes()).hexdigest()
    file_hashes = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (source / "attachments").iterdir() if p.is_file()}
    (backup / "attachment-hashes.json").write_text(json.dumps(file_hashes), encoding="utf-8")
    schema = (ROOT / "docs/mysql-schema.sql").read_text(encoding="utf-8-sig")
    # Binary collation preserves H2 exact matching, including case-sensitive idempotency keys.
    schema = schema.replace("utf8mb4_0900_ai_ci", "utf8mb4_0900_bin")
    schema = re.sub(r" AUTO_INCREMENT=\d+", "", schema)
    if existing == "0":
        runtime.client(config, "USE mail_system;\n" + schema, root=True)
    jdbc = "jdbc:mysql://127.0.0.1:" + str(config["port"]) + "/mail_system?characterEncoding=UTF-8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false&maxAllowedPacket=67108864"
    p = {"source": "jdbc:h2:file:" + str(source / "maildb").replace("\\", "/") + ";ACCESS_MODE_DATA=r;IFEXISTS=TRUE",
         "target": jdbc, "username": config["username"], "password": config["password"],
         "attachments": str(source / "attachments").replace("\\", "/"),
         "secretKeyFile": str(source / "mail-secret.key").replace("\\", "/"),
         "report": str(ROOT / "docs/MySQL迁移结果.json").replace("\\", "/")}
    settings = backup / "migration.properties"
    settings.write_text("\n".join(k + "=" + v for k,v in p.items()), encoding="utf-8")
    m2 = Path.home() / ".m2/repository"
    h2 = next((m2 / "com/h2database/h2/2.3.232").glob("*.jar"))
    mysql = next((m2 / "com/mysql/mysql-connector-j/9.7.0").glob("*.jar"))
    java = Path(os.environ["JAVA_HOME"]) / "bin/java.exe"
    result = subprocess.run([str(java), "-cp", os.pathsep.join([str(h2),str(mysql)]),
                             str(ROOT / "scripts/MigrateDatabase.java"), str(settings)],
                            capture_output=True, creationflags=runtime.HIDDEN, timeout=180)
    if result.returncode:
        (backup / "private-migration-error.log").write_bytes(result.stdout + result.stderr)
        raise RuntimeError("Migration verification failed; inspect private migration log; do not switch runtime")
    if hashlib.sha256((source / "maildb.mv.db").read_bytes()).hexdigest() != source_hash:
        raise RuntimeError("Source file changed unexpectedly")
    for name,digest in file_hashes.items():
        if hashlib.sha256((source / "attachments" / name).read_bytes()).hexdigest() != digest:
            raise RuntimeError("Attachment hash changed")
    report_file = ROOT / "docs/MySQL迁移结果.json"
    report = json.loads(report_file.read_text(encoding="utf-8"))
    report.update({"migrated_at": datetime.now(ZoneInfo("Asia/Shanghai")).isoformat(), "backup": str(backup),
                   "source_sha256": source_hash, "all_attachment_file_hashes_verified": len(file_hashes),
                   "target_port": config["port"], "target_database": "mail_system", "collation": "utf8mb4_0900_bin",
                   "existing_mysql_service_untouched": True})
    report_file.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(result.stdout.decode("utf-8", errors="replace").strip())
    print("H2 source preserved, complete backup retained, attachment SHA-256 verified.")
    print("Migration report: docs/MySQL迁移结果.json")


if __name__ == "__main__":
    main()
