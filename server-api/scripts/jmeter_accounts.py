"""Prepare JMeter load-test accounts without SMTP or OTP.

Server-local CLI. It does not register an HTTP route and does not change login policy.
Sessions it issues expire in 12 hours. Production database names are refused unless
--confirm-production is set. Passwords and tokens are written only to the gitignored CSV.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import secrets
import subprocess
import sys
from datetime import timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from sqlalchemy import delete, select  # noqa: E402

from database import initialize, session  # noqa: E402
from models import (  # noqa: E402
    Account,
    AccountSession,
    PasswordResetToken,
    Room,
    RoomMember,
    UserAuthChallenge,
    now,
)
from user_auth import PASSWORDS, issue_session  # noqa: E402

COUNTS = (10, 30, 50)
SESSION_TTL = timedelta(hours=12)
EMAIL_RE = re.compile(r"^jmeter-(0[1-9]|[1-4][0-9]|50)@local\.invalid$")
BLOCKED_DATABASES = ("potato_server_v2", "mashpotato-server-db")
REPO = Path(__file__).resolve().parents[2]
DATA_DIR = REPO / "tests" / "load" / "jmeter" / "data"
DEFAULT_CSV = DATA_DIR / "users.csv"
DEFAULT_REGISTRY = DATA_DIR / "account-ids.json"


def email_for(index: int) -> str:
    return f"jmeter-{index:02d}@local.invalid"


def is_test_email(email: str) -> bool:
    return EMAIL_RE.fullmatch(email) is not None


def database_target() -> str:
    """Return the URL database.engine() would open.

    A set DATABASE_URL wins, including sqlite://. DB_NAME is used only when
    DATABASE_URL is empty, which is the same choice as database.make_engine().
    """
    url = os.environ.get("DATABASE_URL", "")
    if url:
        return url
    return os.environ.get("DB_NAME", "")


def assert_database_allowed(confirm_production: bool) -> None:
    """Refuse when the process would open a production database."""
    target = database_target()
    if not target:
        raise SystemExit("DATABASE_URL is not set.")
    if target.startswith("sqlite"):
        return
    blocked = any(item in target for item in BLOCKED_DATABASES)
    if blocked and not confirm_production:
        raise SystemExit(
            "Refusing a production database. Re-run with --confirm-production only after a separate approval."
        )


def _whoami() -> str:
    completed = subprocess.run(
        ["whoami"],
        check=True,
        capture_output=True,
        text=True,
    )
    user = completed.stdout.strip()
    if not user:
        raise SystemExit("Could not resolve the current user for the CSV ACL.")
    return user


def owner_read_only(path: Path) -> None:
    """Leave the file readable by the current user only."""
    if os.name == "nt":
        user = _whoami()
        completed = subprocess.run(
            ["icacls", str(path), "/inheritance:r", "/grant:r", f"{user}:(R)"],
            check=False,
            capture_output=True,
            text=True,
        )
        if completed.returncode != 0:
            raise SystemExit("Could not restrict the file to the current user.")
        return
    os.chmod(path, 0o600)


def _write_private(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(text, encoding="utf-8", newline="\n")
    os.replace(temporary, path)
    owner_read_only(path)


def load_registry(path: Path) -> dict[str, str]:
    if not path.is_file():
        return {}
    payload = json.loads(path.read_text(encoding="utf-8"))
    accounts = payload.get("accounts", [])
    found: dict[str, str] = {}
    for row in accounts:
        email = str(row.get("email", ""))
        account_id = str(row.get("accountId", ""))
        if not is_test_email(email) or not account_id:
            raise SystemExit("The account id file contains a non-test row. Refusing to continue.")
        found[email] = account_id
    return found


def save_registry(path: Path, registry: dict[str, str]) -> None:
    rows = [
        {"email": email, "accountId": registry[email]}
        for email in sorted(registry)
        if is_test_email(email)
    ]
    _write_private(path, json.dumps({"accounts": rows}, indent=2) + "\n")


def read_csv(path: Path) -> dict[str, tuple[str, str]]:
    if not path.is_file():
        return {}
    lines = path.read_text(encoding="utf-8-sig").splitlines()
    if not lines:
        return {}
    if lines[0].strip() != "email,password,token":
        raise SystemExit("users.csv header must be email,password,token.")
    found: dict[str, tuple[str, str]] = {}
    for line in lines[1:]:
        if not line.strip():
            continue
        parts = line.split(",", 2)
        if len(parts) != 3 or not is_test_email(parts[0]):
            raise SystemExit("users.csv has a row outside the test account list. Refusing to continue.")
        found[parts[0]] = (parts[1], parts[2])
    return found


def write_csv(path: Path, rows: list[tuple[str, str, str]]) -> None:
    body = ["email,password,token"]
    for email, password, token in rows:
        if not is_test_email(email) or "," in password or "," in token:
            raise SystemExit("Refusing to write a CSV row that run.ps1 cannot parse.")
        body.append(f"{email},{password},{token}")
    _write_private(path, "\n".join(body) + "\n")


def _new_password() -> str:
    return secrets.token_urlsafe(18)


def _password_matches(account: Account, password: str) -> bool:
    if not password:
        return False
    try:
        return bool(PASSWORDS.verify(account.password_hash, password))
    except Exception:
        return False


def _refresh_session(db, account: Account) -> str:
    moment = now()
    open_sessions = db.scalars(
        select(AccountSession).where(
            AccountSession.account_id == account.id,
            AccountSession.revoked_at.is_(None),
        )
    )
    for existing in open_sessions:
        existing.revoked_at = moment
    token, created = issue_session(db, account)
    created.expires_at = moment + SESSION_TTL
    return token


def _emails(count: int) -> list[str]:
    if count not in COUNTS:
        raise SystemExit("count must be 10, 30, or 50.")
    return [email_for(index) for index in range(1, count + 1)]


def _require_recorded(db, email: str, registry: dict[str, str]) -> Account:
    """Return the test account only when the email and the recorded id both match."""
    if not is_test_email(email):
        raise SystemExit("Refusing an email outside the test account list.")
    account_id = registry.get(email)
    if not account_id:
        raise SystemExit(f"No recorded test account id for {email}.")
    account = db.get(Account, account_id)
    if account is None or account.login_email != email:
        raise SystemExit(f"Recorded test account id does not match {email}. Nothing was changed.")
    return account


def provision(count: int, csv_path: Path, registry_path: Path, confirm_production: bool) -> int:
    assert_database_allowed(confirm_production)
    initialize()
    emails = _emails(count)
    registry = load_registry(registry_path)
    previous = read_csv(csv_path)
    with session() as db:
        existing_rows = {
            email: db.scalar(select(Account).where(Account.login_email == email))
            for email in emails
        }
        for email, existing in existing_rows.items():
            recorded = registry.get(email)
            if existing is None:
                if recorded and db.get(Account, recorded) is not None:
                    raise SystemExit(
                        f"Recorded id for {email} belongs to a different account. Nothing was changed."
                    )
                continue
            if recorded != existing.id:
                raise SystemExit(
                    f"{email} already belongs to another account. Nothing was changed."
                )
        created = 0
        issued: dict[str, tuple[str, str]] = {}
        for email in emails:
            existing = existing_rows[email]
            if existing is None:
                password = _new_password()
                account = Account(
                    login_email=email,
                    password_hash=PASSWORDS.hash(password),
                    nickname=f"load-{email[7:9]}",
                    account_type="USER",
                    account_status="ACTIVE",
                    approved=True,
                )
                db.add(account)
                db.flush()
                registry[email] = account.id
                created += 1
            else:
                account = existing
                stored = previous.get(email, ("", ""))[0]
                if _password_matches(account, stored):
                    password = stored
                else:
                    password = _new_password()
                    account.password_hash = PASSWORDS.hash(password)
            issued[email] = (password, _refresh_session(db, account))
        db.commit()
    kept = []
    for email in sorted(set(previous) | set(emails)):
        if email in issued:
            password, token = issued[email]
            kept.append((email, password, token))
        elif email in previous and email in registry:
            password, token = previous[email]
            kept.append((email, password, token))
    write_csv(csv_path, kept)
    save_registry(registry_path, registry)
    print(f"provisioned count={count} created={created} reused={count - created}")
    print(f"csv={csv_path}")
    return created


def list_accounts(count: int, registry_path: Path, confirm_production: bool) -> None:
    assert_database_allowed(confirm_production)
    initialize()
    registry = load_registry(registry_path)
    emails = _emails(count) if count else sorted(registry)
    with session() as db:
        for email in emails:
            if email not in registry:
                print(f"{email} recorded=no")
                continue
            account = _require_recorded(db, email, registry)
            sessions = list(
                db.scalars(
                    select(AccountSession).where(AccountSession.account_id == account.id)
                )
            )
            active = [row for row in sessions if row.revoked_at is None]
            expiry = min((row.expires_at for row in active), default=None)
            print(
                f"{email} id={account.id} active_sessions={len(active)} expires={expiry}"
            )


def expire_sessions(count: int, csv_path: Path, registry_path: Path, confirm_production: bool) -> None:
    assert_database_allowed(confirm_production)
    initialize()
    emails = _emails(count)
    registry = load_registry(registry_path)
    with session() as db:
        accounts = [_require_recorded(db, email, registry) for email in emails]
        moment = now()
        for account in accounts:
            for row in db.scalars(
                select(AccountSession).where(AccountSession.account_id == account.id)
            ):
                row.revoked_at = moment
                row.expires_at = moment
        db.commit()
    previous = read_csv(csv_path)
    if previous:
        write_csv(
            csv_path,
            [
                (email, password, "" if email in emails else token)
                for email, (password, token) in sorted(previous.items())
            ],
        )
    print(f"expired sessions for count={count}")


def _test_account_ids(db, registry: dict[str, str]) -> dict[str, Account]:
    verified: dict[str, Account] = {}
    for email, account_id in registry.items():
        account = db.get(Account, account_id)
        if account is None or account.login_email != email or not is_test_email(email):
            raise SystemExit("A recorded test account id failed verification. Nothing was changed.")
        verified[account.id] = account
    return verified


def _rooms_to_delete(db, target_ids: set[str], verified_ids: set[str]) -> list[Room]:
    memberships = list(
        db.scalars(select(RoomMember).where(RoomMember.account_id.in_(target_ids)))
    )
    room_ids = {row.room_id for row in memberships}
    doomed: list[Room] = []
    for room_id in sorted(room_ids):
        room = db.get(Room, room_id)
        members = list(db.scalars(select(RoomMember).where(RoomMember.room_id == room_id)))
        owner_ids = {
            row.account_id
            for row in members
            if row.room_role == "OWNER" and row.account_id is not None
        }
        member_ids = {row.account_id for row in members}
        if None in member_ids or not owner_ids <= verified_ids or not member_ids <= verified_ids:
            raise SystemExit(
                f"Room {room_id} is not limited to recorded test accounts. Nothing was changed."
            )
        if room is None or (
            room.created_by_account_id is not None
            and room.created_by_account_id not in verified_ids
        ):
            raise SystemExit(f"Room {room_id} was not created by a test account. Nothing was changed.")
        doomed.append(room)
    return doomed


def purge(
    count: int,
    csv_path: Path,
    registry_path: Path,
    confirm_production: bool,
    dry_run: bool,
) -> None:
    assert_database_allowed(confirm_production)
    initialize()
    emails = _emails(count)
    registry = load_registry(registry_path)
    with session() as db:
        accounts = [_require_recorded(db, email, registry) for email in emails]
        verified = _test_account_ids(db, registry)
        target_ids = {account.id for account in accounts}
        if not target_ids <= set(verified):
            raise SystemExit("Purge target failed the recorded id check. Nothing was changed.")
        rooms = _rooms_to_delete(db, target_ids, set(verified))
        print(f"dry_run={str(dry_run).lower()} accounts={len(accounts)} rooms={len(rooms)}")
        for account in accounts:
            print(f"account {account.login_email} id={account.id}")
        for room in rooms:
            print(f"room {room.id}")
        if dry_run:
            db.rollback()
            return
        room_ids = [room.id for room in rooms]
        if room_ids:
            db.execute(delete(RoomMember).where(RoomMember.room_id.in_(room_ids)))
            db.execute(delete(Room).where(Room.id.in_(room_ids)))
        for account in accounts:
            for row in db.scalars(
                select(AccountSession).where(AccountSession.account_id == account.id)
            ):
                db.delete(row)
            for row in db.scalars(
                select(PasswordResetToken).where(PasswordResetToken.account_id == account.id)
            ):
                db.delete(row)
            for row in db.scalars(
                select(UserAuthChallenge).where(UserAuthChallenge.account_id == account.id)
            ):
                db.delete(row)
            db.delete(account)
            registry.pop(account.login_email, None)
        db.commit()
    previous = read_csv(csv_path)
    if previous:
        write_csv(
            csv_path,
            [
                (email, password, token)
                for email, (password, token) in sorted(previous.items())
                if email not in emails
            ],
        )
    save_registry(registry_path, registry)
    print(f"purged count={count}")


def _parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--confirm-production", action="store_true")
    common.add_argument("--csv", type=Path, default=DEFAULT_CSV)
    common.add_argument("--registry", type=Path, default=DEFAULT_REGISTRY)
    parser = argparse.ArgumentParser(description="Prepare local JMeter accounts without sending mail.")
    sub = parser.add_subparsers(dest="command", required=True)

    provision_cmd = sub.add_parser("provision", parents=[common])
    provision_cmd.add_argument("--count", type=int, required=True, choices=COUNTS)

    list_cmd = sub.add_parser("list", parents=[common])
    list_cmd.add_argument("--count", type=int, choices=COUNTS)

    expire_cmd = sub.add_parser("expire", parents=[common])
    expire_cmd.add_argument("--count", type=int, required=True, choices=COUNTS)

    purge_cmd = sub.add_parser("purge", parents=[common])
    purge_cmd.add_argument("--count", type=int, required=True, choices=COUNTS)
    purge_cmd.add_argument("--dry-run", action="store_true")
    return parser


def main(argv: list[str] | None = None) -> None:
    args = _parser().parse_args(argv)
    if args.command == "provision":
        provision(args.count, args.csv, args.registry, args.confirm_production)
    elif args.command == "list":
        list_accounts(args.count or 0, args.registry, args.confirm_production)
    elif args.command == "expire":
        expire_sessions(args.count, args.csv, args.registry, args.confirm_production)
    elif args.command == "purge":
        purge(args.count, args.csv, args.registry, args.confirm_production, args.dry_run)


if __name__ == "__main__":
    main()
