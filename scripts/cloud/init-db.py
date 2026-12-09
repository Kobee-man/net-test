"""Initialize only an empty, dedicated cloud DB. Credentials remain on the server."""
import os
from pathlib import Path
import secrets
import subprocess
import sys

ENV = Path("/etc/jianxin/app.env")


def sql(statement):
    result = subprocess.run(
        ["mysql", "--protocol=socket", "--batch", "--skip-column-names"],
        input=statement, text=True, capture_output=True, check=False,
    )
    if result.returncode:
        raise RuntimeError("Cloud database operation failed (SQL and details withheld)")
    return result.stdout.strip()


if ENV.exists():
    if sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='jianxin';") != "10":
        raise RuntimeError("Existing cloud schema requires offline migration 006; refusing deployment/reinitialization")
    print("Existing cloud database retained; no import or schema upgrade performed.")
else:
    if sql("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='jianxin';") != "0":
        raise RuntimeError("Database name already exists without managed config; refusing overwrite")
    password = secrets.token_hex(32)
    sql("CREATE DATABASE jianxin CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;")
    sql("USE jianxin;\n" + Path(sys.argv[1]).read_text(encoding="utf-8-sig"))
    sql("CREATE USER 'jianxin_app'@'127.0.0.1' IDENTIFIED BY '" + password + "';"
        "GRANT SELECT,INSERT,UPDATE,DELETE ON jianxin.* TO 'jianxin_app'@'127.0.0.1';")
    contents = (
        "SPRING_PROFILES_ACTIVE=mysql\n"
        "DB_URL=jdbc:mysql://127.0.0.1:3306/jianxin?useUnicode=true&characterEncoding=UTF-8"
        "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true"
        "&useSSL=false&maxAllowedPacket=67108864\n"
        "DB_USERNAME=jianxin_app\nDB_PASSWORD=" + password + "\n"
    )
    fd = os.open(ENV, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as output:
        output.write(contents)
    print("Initialized 10 cloud tables, new DML-only credentials; no local business data imported.")
