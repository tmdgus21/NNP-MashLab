import os, re, secrets, hashlib, hmac, ipaddress
from datetime import datetime, timezone, timedelta
from argon2 import PasswordHasher
from argon2.exceptions import VerificationError, InvalidHashError
from fastapi import HTTPException, Request
from sqlalchemy import func, select, update, delete
from database import now, session
from .models import Account, AdminSession, Audit, RateBucket, OTP, uid

PASSWORDS = PasswordHasher()
COOKIE = '__Host-conditional-admin'
PREAUTH = '__Host-conditional-preauth'


def enabled():
    return os.getenv('ADMIN_ENABLED') == '1'


def utc(value):
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def secret():
    value = os.getenv('ADMIN_SECRET', '')
    if len(value) < 32:
        raise HTTPException(503, '관리자 보안 설정이 필요합니다.')
    return value


def mac(value):
    return hmac.new(secret().encode(), value.encode(), hashlib.sha256).hexdigest()


# Personal-information access (고시 제8조) and access-right changes (제5조).
# Other admin audit rows are not deleted by this retention.
ACCESS_ACTIONS = frozenset({"login.success", "privacy.access"})
PERMISSION_ACTIONS = frozenset({
    "account.create",
    "account.role",
    "account.freeze",
    "account.unfreeze",
})
ACCESS_KEEP = timedelta(days=366)
PERMISSION_KEEP = timedelta(days=366 * 3)
_V1 = re.compile(r"\n\[\[audit-v1\]\] ip=(\S*) mac=([0-9a-f]{64})\Z")
_V2 = re.compile(
    r"\n\[\[audit-v2\]\] ip=(\S*) prev=([^|\s]+)\|([0-9a-f]{64}|legacy) mac=([0-9a-f]{64})\Z"
)
_PREV_CLAIM = re.compile(r"prev=([0-9a-f-]{36})\|([0-9a-f]{64})")


def client_ip(request) -> str:
    ip = request.client.host if request is not None and request.client else "unknown"
    try:
        peer = ipaddress.ip_address(ip)
        trusted = [
            ipaddress.ip_network(value.strip())
            for value in os.getenv("ADMIN_TRUSTED_PROXY_CIDRS", "").split(",")
            if value.strip()
        ]
        if any(peer in network for network in trusted):
            ip = str(ipaddress.ip_address(request.headers.get("x-admin-client-ip", ip)))
    except ValueError:
        pass
    return ip.replace("\n", "").replace(" ", "")[:64]


def _audit_key() -> bytes:
    value = os.getenv("APP_SESSION_SECRET") or os.getenv("USER_OTP_SECRET") or os.getenv("ADMIN_SECRET") or ""
    if len(value) < 16 and os.getenv("DATABASE_URL", "").startswith("sqlite"):
        value = "isolated-test-secret-not-for-production"
    if len(value) < 16:
        error(503, "세션 설정이 준비되지 않았습니다.")
    return value.encode()


def _audit_stamp(value: datetime) -> str:
    if value.tzinfo is None:
        value = value.replace(tzinfo=timezone.utc)
    else:
        value = value.astimezone(timezone.utc)
    return value.isoformat()


def _as_utc(value: datetime) -> datetime:
    if value.tzinfo is None:
        return value.replace(tzinfo=timezone.utc)
    return value.astimezone(timezone.utc)


def _parse_audit(stored: str) -> dict | None:
    current = _V2.search(stored)
    if current:
        return {
            "version": 2,
            "human": stored[: current.start()],
            "ip": current.group(1),
            "prev": (current.group(2), current.group(3)),
            "mac": current.group(4),
        }
    previous = _V1.search(stored)
    if previous:
        return {
            "version": 1,
            "human": stored[: previous.start()],
            "ip": previous.group(1),
            "prev": None,
            "mac": previous.group(2),
        }
    return None


def _audit_mac(row, human: str, source_ip: str, prev=None) -> str:
    parts = [
        "audit-v1" if prev is None else "audit-v2",
        row.id,
        row.admin_account_id or "",
        row.action_type,
        row.target_type,
        row.target_id,
        _audit_stamp(row.occurred_at),
        source_ip,
        human,
    ]
    if prev is not None:
        parts.extend(prev)
    payload = "\n".join(parts)
    return hmac.new(_audit_key(), payload.encode(), hashlib.sha256).hexdigest()


def audit_context(db):
    """Earliest signed timestamp, and ids a later row still says were signed."""
    floor = db.scalar(
        select(func.min(Audit.occurred_at)).where(Audit.reason.contains("[[audit-v"))
    )
    claimed: set[str] = set()
    for reason in db.scalars(select(Audit.reason).where(Audit.reason.contains("prev="))):
        if reason:
            claimed.update(match.group(1) for match in _PREV_CLAIM.finditer(reason))
    return floor, claimed


def inspect_audit(row, signed_floor=None, claimed=None) -> dict:
    """Human reason, source IP, and ok | mismatch | missing | legacy."""
    parsed = _parse_audit(row.reason or "")
    if parsed:
        expected = _audit_mac(row, parsed["human"], parsed["ip"], parsed["prev"])
        status = "ok" if hmac.compare_digest(parsed["mac"], expected) else "mismatch"
        return {"human": parsed["human"], "source_ip": parsed["ip"], "integrity": status}
    if claimed and row.id in claimed:
        return {"human": row.reason or "", "source_ip": None, "integrity": "missing"}
    if signed_floor is not None and _as_utc(row.occurred_at) > _as_utc(signed_floor):
        return {"human": row.reason or "", "source_ip": None, "integrity": "missing"}
    return {"human": row.reason or "", "source_ip": None, "integrity": "legacy"}


def log(db, actor, action, target='', reason='', data=None, source_ip=None, target_type=None):
    # Fold optional data into reason; v2.1 audit has no free-form JSON column.
    # The trailer is an HMAC over the stored columns. audit responses strip it.
    detail = reason or ''
    if data:
        detail = (detail + ' ' + str(data)).strip()[:1000]
    ip = (source_ip or "").replace("\n", "").replace(" ", "")[:64]
    kind = target_type
    if kind is None:
        kind = 'account' if action.startswith(('account.', 'otp.', 'login.', 'logout', 'password.')) else 'room'
    previous = db.scalar(select(Audit).order_by(Audit.occurred_at.desc(), Audit.id.desc()).limit(1))
    if previous is None:
        prev = ("-", "legacy")
    else:
        parsed = _parse_audit(previous.reason or "")
        prev = (previous.id, parsed["mac"] if parsed else "legacy")
    row = Audit(
        id=uid(),
        admin_account_id=actor if actor not in ('system', 'server-operator', 'request') else None,
        action_type=action,
        target_type=kind,
        target_id=str(target or actor or ''),
        occurred_at=now(),
    )
    row.reason = (
        f"{detail}\n[[audit-v2]] ip={ip} prev={prev[0]}|{prev[1]} "
        f"mac={_audit_mac(row, detail, ip, prev)}"
    )
    db.add(row)
    return row


def purge_expired_statutory_audit_logs() -> dict[str, int]:
    """Delete access rows past 366 days and permission rows past 1098 days.

    Younger statutory rows and every other audit action stay.
    """
    moment = now()
    with session() as db:
        access = db.execute(
            delete(Audit).where(
                Audit.action_type.in_(ACCESS_ACTIONS),
                Audit.occurred_at < moment - ACCESS_KEEP,
            )
        ).rowcount
        permission = db.execute(
            delete(Audit).where(
                Audit.action_type.in_(PERMISSION_ACTIONS),
                Audit.occurred_at < moment - PERMISSION_KEEP,
            )
        ).rowcount
        db.commit()
    return {"access": access or 0, "permission": permission or 0}


def error(code, message):
    raise HTTPException(code, message)


def origin(request):
    if request.headers.get('origin') != os.getenv('ADMIN_ORIGIN', 'https://oranganman.site'):
        error(403, '요청 출처를 확인할 수 없습니다.')


def preauth(request):
    origin(request)
    token = request.cookies.get(PREAUTH, '')
    if not token or not hmac.compare_digest(token, request.headers.get('x-csrf-token', '')):
        error(403, '보안 토큰을 새로 받아 주세요.')
    try:
        stamp, nonce, signature = token.split('.')
        valid = hmac.compare_digest(mac(stamp + '.' + nonce), signature) and 0 <= now().timestamp() - int(stamp) < 600
    except (ValueError, TypeError):
        valid = False
    if not valid:
        error(403, '보안 토큰이 만료됐습니다.')


def rate(db, request, account=''):
    # Only configured proxy peers may supply Caddy's overwritten client-IP header.
    ip = client_ip(request)
    for name, limit in [('ip:' + ip, 120), ('account:' + account, 20)] if account else [('ip:' + ip, 120)]:
        key = digest(name)
        dialect = db.bind.dialect.name
        from sqlalchemy.dialects.postgresql import insert as pg_insert
        from sqlalchemy.dialects.sqlite import insert as sqlite_insert
        insert = pg_insert if dialect == 'postgresql' else sqlite_insert
        db.execute(insert(RateBucket).values(key=key, count=0, reset=now() + timedelta(minutes=1)).on_conflict_do_nothing(index_elements=['key']))
        row = db.scalar(select(RateBucket).where(RateBucket.key == key).with_for_update())
        if utc(row.reset) <= now():
            row.count, row.reset = 0, now() + timedelta(minutes=1)
        row.count += 1
        if row.count > limit:
            error(429, '요청이 너무 많습니다. 잠시 후 다시 시도하세요.')
    db.execute(delete(RateBucket).where(RateBucket.reset < now() - timedelta(days=1)).execution_options(synchronize_session=False))


def revoke(db, account_id):
    db.execute(
        update(AdminSession)
        .where(AdminSession.account_id == account_id, AdminSession.revoked_at.is_(None))
        .values(revoked_at=now())
    )
    db.execute(update(OTP).where(OTP.account_id == account_id).values(used=True))


def failure(db, account, kind):
    account.failures += 1
    if account.failures >= 5:
        account.frozen = True
        revoke(db, account.id)
    log(db, account.id, kind, account.id, data={'failures': account.failures, 'frozen': account.frozen})


def session_by_token(db, token: str):
    if not token:
        return None
    return db.scalar(select(AdminSession).where(AdminSession.token_hash == digest(token)))


def authenticate(db, request, write=False, super_only=False):
    rate(db, request)
    token = request.cookies.get(COOKIE, '')
    row = session_by_token(db, token)
    if not row or row.revoked or utc(row.expires) <= now():
        error(401, '관리자 로그인이 필요합니다.')
    account = db.scalar(select(Account).where(Account.id == row.account_id).with_for_update())
    db.refresh(row)
    if row.revoked or utc(row.expires) <= now():
        error(401, '관리자 로그인이 필요합니다.')
    if not account or account.frozen or not account.approved:
        error(403, '사용할 수 없는 관리자 계정입니다.')
    if account.account_type != 'ADMIN':
        error(403, '사용할 수 없는 관리자 계정입니다.')
    if write:
        origin(request)
        if not hmac.compare_digest(row.csrf or '', request.headers.get('x-csrf-token', '')):
            error(403, '보안 토큰이 올바르지 않습니다.')
    if super_only and account.role != 'SUPER_ADMIN':
        error(403, '최고 관리자 권한이 필요합니다.')
    return account, row


def send_otp(email, code):
    from mail_otp import send_otp_email

    send_otp_email(
        email,
        code,
        subject='[조건부 OK] 관리자 로그인 인증번호',
        body=f'인증번호: {code}\n5분 안에 입력해 주세요. 요청하지 않았다면 관리자에게 문의하세요.',
    )
