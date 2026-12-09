"""Package an explicit allowlist of code artifacts and deploy over verified SSH."""
from pathlib import Path
import hashlib
import json
import subprocess
import tarfile
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[2]
TARGET = "ubuntu@1.15.57.131"
SSH = ["ssh", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ConnectTimeout=10"]


def run(args):
    subprocess.run(args, check=True)


if __name__ == "__main__":
    release = datetime.now(ZoneInfo("Asia/Shanghai")).strftime("%Y%m%d-%H%M%S")
    stage = ROOT / "data" / ("cloud-release-" + release)
    stage.mkdir(parents=True)
    files = {
        "backend.jar": ROOT / "backend/target/mail-system-backend-0.1.0-SNAPSHOT.jar",
        "schema.sql": ROOT / "docs/mysql-schema.sql",
        "006-mysql-super-admin.sql": ROOT / "docs/migrations/006-mysql-super-admin.sql",
    }
    for file in (ROOT / "frontend/dist").rglob("*"):
        if file.is_file():
            files["web/" + file.relative_to(ROOT / "frontend/dist").as_posix()] = file
    for file in Path(__file__).parent.iterdir():
        if file.suffix in (".sh", ".cnf", ".conf", ".service", ".properties") or file.name in ("init-db.py", "upgrade-super-admin.py"):
            files[file.name] = file
    hashes = {}
    for name, source in files.items():
        data = source.read_bytes()
        if name != "backend.jar" and not name.startswith("web/"):
            data = data.replace(b"\r\n", b"\n")
        destination = stage / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
        hashes[name] = hashlib.sha256(data).hexdigest()
    (stage / "manifest.sha256").write_text(
        "".join(f"{digest}  {name}\n" for name, digest in hashes.items()), encoding="ascii", newline="\n")
    archive = stage.with_suffix(".tar.gz")
    with tarfile.open(archive, "w:gz") as package:
        for file in stage.rglob("*"):
            if file.is_file():
                package.add(file, arcname=file.relative_to(stage).as_posix())
    remote_dir = "/home/ubuntu/jianxin-release-" + release
    run(SSH + [TARGET, "umask 077; mkdir " + remote_dir])
    run(["scp", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes", str(archive), TARGET + ":" + remote_dir + "/release.tar.gz"])
    run(SSH + [TARGET, "cd " + remote_dir + " && tar -xzf release.tar.gz && bash -n provision.sh manage.sh && python3 -m py_compile init-db.py && sudo -n bash provision.sh " + release + " 1.15.57.131"])
    evidence = {"release": release, "server": TARGET, "artifacts": hashes,
                "local_data_uploaded": False, "database_policy": "initialize only if absent; retain existing database and data on upgrade"}
    (ROOT / "docs/云部署制品.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("Code-only cloud deployment completed; local database and credentials not uploaded.")
