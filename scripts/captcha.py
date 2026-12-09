"""Require human input, or an explicitly provided answer for isolated test fixtures."""
import base64
import os
import tempfile
from pathlib import Path


def answer(call, path="/auth/captcha"):
    challenge = call(path)
    raw = challenge["image"].split(",", 1)[1]
    fixed = os.environ.get("MAIL_TEST_CAPTCHA_ANSWER")
    if fixed:
        return {"captchaId": challenge["id"], "captchaAnswer": fixed}
    # No OCR or production bypass: synthetic checks on a normal runtime need a person.
    handle, name = tempfile.mkstemp(prefix="mail-captcha-", suffix=".png")
    try:
        with os.fdopen(handle, "wb") as output:
            output.write(base64.b64decode(raw))
        print("Open this local CAPTCHA image: " + name)
        value = input("Enter the 5 characters shown (valid 3 minutes): ").strip()
        return {"captchaId": challenge["id"], "captchaAnswer": value}
    finally:
        Path(name).unlink(missing_ok=True)


def auth_body(call, body):
    result = dict(body)
    result.update(answer(call))
    return result
