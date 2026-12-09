"""Two-phase, local-only restart check; state contains test tokens and stays in ignored data/."""
import argparse
import hashlib
import json
import secrets
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
import sys
sys.path.insert(0, str(ROOT / "scripts"))
from captcha import auth_body
STATE = ROOT / "data" / "persistence-state.json"
REPORT = ROOT / "docs" / "持久化验收结果.json"


def call(path, token=None, body=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request("http://127.0.0.1:8080/api" + path,
        data=None if body is None else json.dumps(body).encode(), headers=headers)
    with urllib.request.urlopen(request, timeout=90) as response:
        raw = response.read()
        return raw if path.startswith("/attachments/") else json.loads(raw)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("phase", choices=["setup", "verify"])
    args = parser.parse_args()
    if args.phase == "setup":
        suffix = secrets.token_hex(5)
        password = secrets.token_urlsafe(20)
        sender = call("/auth/register", body=auth_body(call, {"email": "persist-a" + suffix, "displayName": "持久化测试甲", "password": password}))
        reader = call("/auth/register", body=auth_body(call, {"email": "persist-b" + suffix, "displayName": "持久化测试乙", "password": password}))
        token = sender["token"]
        boundary = "----mailpractice" + secrets.token_hex(8)
        payload = "重启后附件仍应完整。\n".encode()
        multipart = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="restart.txt"\r\nContent-Type: text/plain\r\n\r\n'.encode() + payload + f'\r\n--{boundary}--\r\n'.encode())
        upload = urllib.request.Request("http://127.0.0.1:8080/api/attachments", data=multipart,
            headers={"Authorization": "Bearer " + token, "Content-Type": "multipart/form-data; boundary=" + boundary})
        with urllib.request.urlopen(upload) as response:
            attachment = json.load(response)
        call("/contacts", token, {"name": "持久化联系人", "email": reader["user"]["email"]})
        call("/drafts", token, {"recipients": reader["user"]["email"], "subject": "保留草稿", "body": "重启草稿", "attachmentIds": []})
        send_input = {"recipients": reader["user"]["email"], "subject": "重启持久化验收", "body": "重启后正文仍应完整。", "attachmentIds": [attachment["id"]], "requestId": secrets.token_hex(16)}
        task = call("/mail/send", token, send_input)
        assert task["status"] == "DELIVERED"
        entry = call("/mail", reader["token"])["items"][0]
        detail = call("/mail/" + str(entry["id"]), reader["token"])
        state = {"sender_token": token, "reader_token": reader["token"], "entry_id": entry["id"],
                 "attachment_id": detail["attachments"][0]["id"], "sha256": hashlib.sha256(payload).hexdigest(),
                 "send_input": send_input, "job_id": task["id"]}
        STATE.parent.mkdir(exist_ok=True)
        STATE.write_text(json.dumps(state), encoding="utf-8")
        print("SETUP OK: now stop and restart the app without deleting data.")
    else:
        state = json.loads(STATE.read_text(encoding="utf-8-sig"))
        detail = call("/mail/" + str(state["entry_id"]), state["reader_token"])
        assert "重启后正文仍应完整" in detail["body"]
        assert hashlib.sha256(call("/attachments/" + state["attachment_id"], state["reader_token"])).hexdigest() == state["sha256"]
        assert any(c["name"] == "持久化联系人" for c in call("/contacts", state["sender_token"]))
        assert any(d["subject"] == "保留草稿" for d in call("/drafts", state["sender_token"]))
        replay_verified = False
        if "job_id" in state:
            replay = call("/mail/send", state["sender_token"], state["send_input"])
            assert replay["id"] == state["job_id"] and replay["status"] == "DELIVERED"
            assert call("/mail", state["reader_token"])["total"] == 1
            replay_verified = True
        mysql_config = ROOT / "data/mysql-runtime.json"
        database = "MySQL persistent project instance" if mysql_config.exists() else "H2 file (legacy)"
        result = {"database": database, "restart_verified": True, "mail": True, "attachment_sha256": True,
                  "draft": True, "contact": True, "session": True, "idempotent_replay_after_restart": replay_verified, "scope": "local development environment"}
        REPORT.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("VERIFY OK: mail, attachment bytes, draft, contact and session survived restart.")


if __name__ == "__main__":
    main()
