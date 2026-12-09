"""Bounded, read-only cloud security configuration checks (35 sequential CAPTCHA probes)."""
from collections import Counter
import http.client
import json
from pathlib import Path
import ssl
import stat
import subprocess

context = ssl.create_default_context(cafile="/etc/jianxin/tls/server.crt")
# Connection stays on server loopback; certificate chain is pinned, public IP is its SAN.
context.check_hostname = False
responses = Counter()
for index in range(35):
    connection = http.client.HTTPSConnection("127.0.0.1", context=context, timeout=10)
    connection.request("GET", "/api/auth/captcha", headers={"Host": "1.15.57.131",
        "X-Real-IP": "203.0.113." + str(index + 1), "X-Forwarded-For": "203.0.113." + str(index + 1)})
    response = connection.getresponse()
    responses[str(response.status) + ":" + ("json" if "json" in response.getheader("Content-Type", "") else "html")] += 1
    response.read()
    connection.close()
assert any(key.startswith("429:") for key in responses), "CAPTCHA limit missing"
assert responses["200:json"] <= 20, "Spoofed IP bypassed backend limit"
assert responses["429:html"] > 0, "Nginx rate limiting did not trigger"

grants = subprocess.check_output(["mysql", "--batch", "--skip-column-names", "-e",
    "SHOW GRANTS FOR 'jianxin_app'@'127.0.0.1';"], text=True)
assert all(word not in grants for word in ["ALL PRIVILEGES", "GRANT OPTION", "SUPER", "FILE,", "CREATE", "DROP", "ALTER"])
assert "SELECT, INSERT, UPDATE, DELETE" in grants
permissions = {}
for name in ["/etc/jianxin/app.env", "/etc/jianxin/tls/server.key", "/opt/jianxin/data/mail-secret.key"]:
    permissions[name] = oct(stat.S_IMODE(Path(name).stat().st_mode))
    assert permissions[name] == "0o600"
listeners = subprocess.check_output(["ss", "-ltn"], text=True)
for port in [8080, 2525, 3306]:
    assert "127.0.0.1:" + str(port) in listeners
    assert "0.0.0.0:" + str(port) not in listeners
subprocess.run(["nginx", "-t"], check=True)
data = {
    "verified": True, "captcha_probes": 35, "sequential_not_load_test": True,
    "responses": dict(responses), "forged_forwarded_headers_bypass": False,
    "mysql_app_dml_only": True, "private_file_permissions": permissions,
    "api_smtp_mysql_loopback": True,
    "fail2ban": subprocess.check_output(["systemctl", "is-active", "fail2ban"], text=True).strip(),
    "public_firewall": "not changed; cloud console rules remain user controlled",
}
Path("/home/ubuntu/jianxin-security-config-report.json").write_text(json.dumps(data, indent=2) + "\n")
print("SECURITY CONFIG OK: Nginx/backend429, forged IP ignored, DML-only grants, private files600, internal listeners.")
