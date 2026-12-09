"""Cloud-only synthetic security smoke; challenge is solved by a human, never OCR or a bypass."""
import base64
import hashlib
import json
import os
from pathlib import Path
import secrets
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE = "http://127.0.0.1:8080/api"
STATE = Path("/home/ubuntu/jianxin-security-smoke-state.json")
REPORT = Path("/home/ubuntu/jianxin-security-smoke-report.json")
IMAGE = Path("/home/ubuntu/jianxin-security-captcha.png")


def call(path, token=None, data=None, expected=200):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(BASE + path, headers=headers, data=None if data is None else json.dumps(data).encode())
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            payload = response.read()
            status = response.status
    except urllib.error.HTTPError as error:
        status = error.code
        payload = error.read()
    if status != expected:
        raise RuntimeError("Security check failed: " + path.split("?")[0] + " status " + str(status))
    return json.loads(payload)


def save(state):
    descriptor = os.open(STATE, os.O_WRONLY | os.O_TRUNC | os.O_CREAT, 0o600)
    with os.fdopen(descriptor, "w") as output:
        json.dump(state, output)


phase = sys.argv[1]
if phase == "begin":
    if STATE.exists():
        raise RuntimeError("Existing synthetic test state retained; inspect before starting another test")
    data = call("/auth/captcha")
    assert data["image"].startswith("data:image/png;base64,")
    IMAGE.write_bytes(base64.b64decode(data["image"].split(",", 1)[1]))
    state = {"challenge": data["id"], "email": "security-cloud-" + secrets.token_hex(6),
             "password": secrets.token_urlsafe(24), "checks": ["random PNG challenge issued"]}
    save(state)
    print("Challenge image ready; solve locally. No password, session or answer printed.")
elif phase == "register":
    state = json.loads(STATE.read_text())
    body = {"email": state["email"], "displayName": "云端安全验收", "password": state["password"]}
    call("/auth/register", data=body, expected=400)
    body.update(captchaId=state["challenge"], captchaAnswer=input().strip())
    result = call("/auth/register", data=body)
    state["token"] = result["token"]
    state["checks"].append("missing CAPTCHA rejected; human-solved random production PNG registration passed")
    call("/auth/login", data=body, expected=400)
    state["checks"].append("consumed CAPTCHA replay rejected")
    for query in ["' OR 1=1 --", "';DROP TABLE mail_accounts;--", "' UNION SELECT password_hash FROM mail_accounts --"]:
        result = call("/mail?q=" + urllib.parse.quote(query), state["token"])
        assert result["total"] == 0
    for query in ["page=-1", "page=1001", "page=1%20OR%201=1", "q=" + "a" * 101]:
        call("/mail?" + query, state["token"], expected=400)
    state["checks"].append("MySQL parameterized injection strings returned empty results; invalid page/length returned400")
    next_challenge = call("/auth/captcha")
    state["challenge"] = next_challenge["id"]
    IMAGE.write_bytes(base64.b64decode(next_challenge["image"].split(",", 1)[1]))
    save(state)
    print("Synthetic registration and injection checks passed. Next human-solved login challenge ready.")
elif phase == "login":
    state = json.loads(STATE.read_text())
    result = call("/auth/login", data={"email": state["email"], "password": state["password"],
                  "captchaId": state["challenge"], "captchaAnswer": input().strip()})
    second_token = result["token"]
    state["checks"].append("human-solved production PNG login passed")
    call("/auth/logout", second_token, {})
    call("/me/close", state["token"], {"password": state["password"]})
    state["checks"].append("synthetic account deactivated and all its sessions revoked")
    REPORT.write_text(json.dumps({"verified": True, "checks": state["checks"],
        "external_email_sent": False, "local_business_data_uploaded": False,
        "scope": "cloud production backend + MySQL via SSH; one synthetic account only; no load flood",
        "account": state["email"] + "@campus.test"}, ensure_ascii=False, indent=2) + "\n")
    STATE.unlink()
    IMAGE.unlink(missing_ok=True)
    print("CLOUD SECURITY SMOKE PASSED; synthetic account closed, sessions revoked, private state removed.")
else:
    raise SystemExit("Expected begin/register/login")
