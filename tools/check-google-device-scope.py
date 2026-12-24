"""Probe the configured TV client. Print only the status, never the challenge."""
import json
import os
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, build_opener


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def main():
    path = Path(__file__).resolve().parents[1] / "legacy/local.properties"
    settings = dict(line.strip().split("=", 1) for line in path.read_text().splitlines()
                    if "=" in line) if path.exists() else {}
    client = os.environ.get("PLASMA_GOOGLE_CLIENT_ID") or settings.get("plasma.googleClientId")
    if not client:
        raise SystemExit("TV client ID missing")
    body = urlencode({"client_id": client, "scope": "https://www.googleapis.com/auth/drive.file"}).encode()
    try:
        with build_opener(NoRedirect).open("https://oauth2.googleapis.com/device/code", body, timeout=15) as r:
            reply = json.load(r)
            print(f"HTTP {r.status}; challenge received: {bool(reply.get('device_code'))}; "
                  f"complete verification URL: {bool(reply.get('verification_uri_complete') or reply.get('verification_url_complete'))}")
    except HTTPError as e:
        error = json.load(e).get("error") if e.code == 400 else None
        raise SystemExit(f"HTTP {e.code} " + ("invalid_scope" if error == "invalid_scope" else "request rejected"))


if __name__ == "__main__":
    main()
