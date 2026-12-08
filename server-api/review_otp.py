"""Review-only login OTP page. Off unless two user emails and a long key are set.

Does not change signup, login, reset, or rate limits. The code stays in memory for
the same five minutes as the login OTP and is never written to the database or logs.
"""
from __future__ import annotations

import hashlib
import hmac
import html
import ipaddress
import os
import re
import threading
import time
from datetime import datetime
from urllib.parse import parse_qs

from fastapi import APIRouter, Request
from fastapi.responses import HTMLResponse

router = APIRouter()

_LOCK = threading.Lock()
_HITS: dict[str, list[float]] = {}
_CODES: dict[str, tuple[str, datetime]] = {}
_LIMIT = 10
_WINDOW_SECONDS = 600
_KEY_MIN = 24
# RFC1918, loopback, IPv6 ULA and link-local. Not ipaddress.is_private:
# Python 3.14 also marks documentation ranges such as 203.0.113.0/24 private.
_PROXY_PEERS = (
    ipaddress.ip_network("10.0.0.0/8"),
    ipaddress.ip_network("172.16.0.0/12"),
    ipaddress.ip_network("192.168.0.0/16"),
    ipaddress.ip_network("127.0.0.0/8"),
    ipaddress.ip_network("::1/128"),
    ipaddress.ip_network("fc00::/7"),
    ipaddress.ip_network("fe80::/10"),
)
_EMAIL = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")
_NO_STORE = {
    "Cache-Control": "no-store",
    "Pragma": "no-cache",
    "Referrer-Policy": "no-referrer",
    "X-Content-Type-Options": "nosniff",
    "X-Robots-Tag": "noindex",
    "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
}


def reset_state() -> None:
    with _LOCK:
        _HITS.clear()
        _CODES.clear()


def _emails() -> tuple[str, str] | None:
    if os.getenv("REVIEW_OTP_ENABLED") != "1":
        return None
    if len(os.getenv("REVIEW_OTP_KEY", "")) < _KEY_MIN:
        return None
    parts = [item.strip().lower() for item in os.getenv("REVIEW_OTP_EMAILS", "").split(",") if item.strip()]
    if len(parts) != 2 or len(set(parts)) != 2:
        return None
    if any(_EMAIL.fullmatch(item) is None for item in parts):
        return None
    return parts[0], parts[1]


def note_login_code(email: str, code: str) -> None:
    allowed = _emails()
    if allowed is None or not re.fullmatch(r"\d{6}", code):
        return
    normalized = email.strip().lower()
    if normalized not in allowed:
        return
    from database import now
    from user_auth import OTP_TTL

    with _LOCK:
        _CODES[normalized] = (code, now() + OTP_TTL)


def _from_trusted_proxy(request: Request) -> bool:
    """Honor proxy headers only from the immediate peer, not from the client."""
    host = request.client.host if request.client else ""
    try:
        peer = ipaddress.ip_address(host)
    except ValueError:
        return False
    configured = [
        value.strip()
        for value in os.getenv("ADMIN_TRUSTED_PROXY_CIDRS", "").split(",")
        if value.strip()
    ]
    if configured:
        networks = []
        for value in configured:
            try:
                networks.append(ipaddress.ip_network(value))
            except ValueError:
                continue
        return any(peer in network for network in networks)
    return any(peer in network for network in _PROXY_PEERS)


def _https(request: Request) -> bool:
    if _from_trusted_proxy(request):
        forwarded = request.headers.get("x-forwarded-proto", "")
        if forwarded:
            return forwarded.split(",")[0].strip().lower() == "https"
    return request.url.scheme == "https"


def _client_ip(request: Request) -> str:
    if _from_trusted_proxy(request):
        raw = request.headers.get("x-admin-client-ip", "")
        try:
            return str(ipaddress.ip_address(raw.strip()))
        except ValueError:
            pass
    host = request.client.host if request.client else "unknown"
    return host.replace("\n", "")[:64]


def _allowed(ip: str) -> bool:
    moment = time.monotonic()
    with _LOCK:
        hits = [stamp for stamp in _HITS.get(ip, []) if moment - stamp < _WINDOW_SECONDS]
        if len(hits) >= _LIMIT:
            _HITS[ip] = hits
            return False
        hits.append(moment)
        _HITS[ip] = hits
        return True


def _key_matches(given: str) -> bool:
    expected = os.getenv("REVIEW_OTP_KEY", "")
    if len(expected) < _KEY_MIN or not given or len(given) > 200:
        return False
    return hmac.compare_digest(
        hashlib.sha256(expected.encode()).digest(),
        hashlib.sha256(given.encode()).digest(),
    )


def _current_codes() -> list[tuple[str, str | None]]:
    from database import now

    allowed = _emails()
    if allowed is None:
        return []
    moment = now()
    shown: list[tuple[str, str | None]] = []
    with _LOCK:
        for email in allowed:
            row = _CODES.get(email)
            if row is None or row[1] <= moment:
                _CODES.pop(email, None)
                shown.append((email, None))
            else:
                shown.append((email, row[0]))
    return shown


def _page(body: str, status: int = 200) -> HTMLResponse:
    return HTMLResponse(
        f"""<!doctype html><html lang="ko"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>심사 인증번호</title>
<style>
body{{font:16px system-ui;background:#fffaf0;color:#3c1e1e;max-width:420px;margin:48px auto;padding:24px}}
input,button{{font:inherit;width:100%;box-sizing:border-box}}
input{{padding:12px;margin:12px 0;border:1px solid #e0c9a6;border-radius:10px}}
button{{padding:12px;background:#ffb300;color:#3c1e1e;border:0;border-radius:10px;font-weight:700}}
code{{font-size:28px;letter-spacing:4px}}
p{{line-height:1.5}}
</style>
{body}
</html>""",
        status_code=status,
        headers=_NO_STORE,
    )


def _form(failed: bool = False) -> str:
    notice = "<p>접근키를 확인해 주세요.</p>" if failed else ""
    return f"""{notice}
<form method="post" action="/review/otp" autocomplete="off">
<label>접근키<input type="password" name="key" autocomplete="off" maxlength="200" required></label>
<button type="submit">인증번호 보기</button>
</form>
<p>앱에서 로그인을 요청한 뒤 5분 안에 확인하세요.</p>"""


def _result() -> str:
    rows = []
    for email, code in _current_codes():
        safe_email = html.escape(email)
        if code is None:
            rows.append(f"<p>{safe_email}<br>발송된 인증번호가 없습니다.</p>")
        else:
            rows.append(f"<p>{safe_email}<br><code>{html.escape(code)}</code></p>")
    return "<h1>심사 인증번호</h1>" + "".join(rows) + _form()


def _missing() -> HTMLResponse:
    return _page("<p>없는 페이지입니다.</p>", 404)


@router.api_route("/review/otp", methods=["GET", "POST"], include_in_schema=False)
async def review_otp_page(request: Request):
    if _emails() is None or not _https(request):
        return _missing()
    if not _allowed(_client_ip(request)):
        return _page("<p>요청이 너무 많습니다. 잠시 후 다시 시도하세요.</p>", 429)
    if request.method == "GET":
        return _page("<h1>심사 인증번호</h1>" + _form())
    raw = await request.body()
    given = ""
    if len(raw) <= 2048:
        given = parse_qs(raw.decode("utf-8", "replace"), max_num_fields=3).get("key", [""])[0]
    if not _key_matches(given):
        return _page("<h1>심사 인증번호</h1>" + _form(failed=True), 401)
    return _page(_result())
