import os

os.environ["DATABASE_URL"] = "sqlite://"
os.environ["ADMIN_ENABLED"] = "0"
import subprocess
import sys
import tempfile
import unittest
from datetime import timedelta, timezone
from pathlib import Path

from sqlalchemy import select

import database as database_module
from database import initialize, session
from models import Account, AccountSession, Room, RoomMember, now
from scripts.jmeter_accounts import (
    BLOCKED_DATABASES,
    database_target,
    email_for,
    expire_sessions,
    is_test_email,
    load_registry,
    main,
    owner_read_only,
    provision,
    purge,
    read_csv,
)
from user_auth import PASSWORDS


_ENV_KEYS = ("DATABASE_URL", "DB_NAME", "ADMIN_ENABLED")


def _reset_engine() -> None:
    previous = database_module._engine
    database_module._engine = None
    if previous is not None:
        previous.dispose()


def _restore_env(saved: dict[str, str | None]) -> None:
    for key, value in saved.items():
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value


class JmeterAccountTests(unittest.TestCase):
    def setUp(self):
        self._saved_env = {key: os.environ.get(key) for key in _ENV_KEYS}
        os.environ["DATABASE_URL"] = "sqlite://"
        os.environ["ADMIN_ENABLED"] = "0"
        _reset_engine()
        initialize()
        self.tmp = tempfile.TemporaryDirectory()
        self.csv = Path(self.tmp.name) / "users.csv"
        self.registry = Path(self.tmp.name) / "account-ids.json"

    def tearDown(self):
        self.tmp.cleanup()
        _restore_env(self._saved_env)
        _reset_engine()

    def test_provision_is_idempotent_and_sessions_last_twelve_hours(self):
        provision(10, self.csv, self.registry, False)
        first = read_csv(self.csv)
        with session() as db:
            first_session = db.scalar(
                select_active(email_for(1))
            )
            first_expiry = first_session.expires_at
            if first_expiry.tzinfo is None:
                first_expiry = first_expiry.replace(tzinfo=timezone.utc)
            self.assertGreater(first_expiry, now() + timedelta(hours=11))
            self.assertLess(first_expiry, now() + timedelta(hours=13))
        provision(10, self.csv, self.registry, False)
        second = read_csv(self.csv)
        self.assertEqual(set(first), set(second))
        self.assertEqual(first[email_for(1)][0], second[email_for(1)][0])
        self.assertNotEqual(first[email_for(1)][1], second[email_for(1)][1])
        with session() as db:
            rows = list(db.scalars(select_all(email_for(1))))
            self.assertEqual(1, len([row for row in rows if row.revoked_at is None]))
            self.assertEqual(1, len([row for row in rows if row.revoked_at is not None]))
            accounts = list(db.scalars(select(Account)))
            self.assertEqual(10, len(accounts))

    def test_existing_email_stops_without_changes(self):
        with session() as db:
            occupant = Account(
                login_email=email_for(1),
                password_hash=PASSWORDS.hash("long-enough-password"),
                nickname="real",
                account_type="USER",
                account_status="ACTIVE",
                approved=True,
            )
            db.add(occupant)
            db.commit()
            occupant_id = occupant.id
            occupant_hash = occupant.password_hash
        with self.assertRaises(SystemExit):
            provision(10, self.csv, self.registry, False)
        with session() as db:
            row = db.get(Account, occupant_id)
            self.assertEqual(occupant_hash, row.password_hash)
            self.assertEqual("real", row.nickname)
            self.assertEqual(1, len(list(db.scalars(select(Account)))))
        self.assertFalse(self.csv.exists())

    def test_purge_refuses_a_room_with_a_real_member(self):
        provision(10, self.csv, self.registry, False)
        with session() as db:
            owner = db.scalar(select(Account).where(Account.login_email == email_for(1)))
            outsider = Account(
                login_email="person@example.test",
                password_hash=PASSWORDS.hash("long-enough-password"),
                nickname="person",
                account_type="USER",
                account_status="ACTIVE",
                approved=True,
            )
            db.add(outsider)
            db.flush()
            room = Room(
                code="JM000001",
                title="load-shared",
                starts_at=now(),
                ends_at=now() + timedelta(hours=2),
                created_by_account_id=owner.id,
            )
            db.add(room)
            db.flush()
            db.add(
                RoomMember(
                    room_id=room.id,
                    account_id=owner.id,
                    nickname="load-01",
                    room_role="OWNER",
                )
            )
            db.add(
                RoomMember(
                    room_id=room.id,
                    account_id=outsider.id,
                    nickname="person",
                    room_role="MEMBER",
                )
            )
            db.commit()
            outsider_id = outsider.id
        with self.assertRaises(SystemExit):
            purge(10, self.csv, self.registry, False, False)
        with session() as db:
            self.assertIsNotNone(db.get(Account, outsider_id))
            self.assertEqual(11, len(list(db.scalars(select(Account)))))

    def test_dry_run_keeps_rows_and_purge_removes_only_recorded_accounts(self):
        provision(10, self.csv, self.registry, False)
        registry = load_registry(self.registry)
        with session() as db:
            owner = db.get(Account, registry[email_for(1)])
            guest = Account(
                login_email="guest-keep@local.invalid",
                password_hash=PASSWORDS.hash("long-enough-password"),
                nickname="guest",
                account_type="GUEST",
                account_status="ACTIVE",
                approved=True,
            )
            db.add(guest)
            room = Room(
                code="JM000002",
                title="load-1",
                starts_at=now(),
                ends_at=now() + timedelta(hours=2),
                created_by_account_id=owner.id,
            )
            db.add(room)
            db.flush()
            db.add(
                RoomMember(
                    room_id=room.id,
                    account_id=owner.id,
                    nickname="load-01",
                    room_role="OWNER",
                )
            )
            db.commit()
            guest_id = guest.id
            room_id = room.id
        purge(10, self.csv, self.registry, False, True)
        with session() as db:
            self.assertIsNotNone(db.get(Room, room_id))
            self.assertIsNotNone(db.get(Account, registry[email_for(1)]))
        purge(10, self.csv, self.registry, False, False)
        with session() as db:
            self.assertIsNone(db.get(Room, room_id))
            self.assertIsNone(db.get(Account, registry[email_for(1)]))
            self.assertIsNotNone(db.get(Account, guest_id))
            self.assertFalse(
                any(is_test_email(row.login_email) for row in db.scalars(select(Account)))
            )

    def test_expire_revokes_sessions_and_csv_stays_private(self):
        provision(10, self.csv, self.registry, False)
        expire_sessions(10, self.csv, self.registry, False)
        with session() as db:
            rows = list(db.scalars(select_all(email_for(1))))
            self.assertTrue(rows)
            self.assertTrue(all(row.revoked_at is not None for row in rows))
        self.assertEqual("", read_csv(self.csv)[email_for(1)][1])
        self._assert_owner_only(self.csv)

    def test_stdout_omits_secrets_and_run_ps1_can_parse_the_csv(self):
        from io import StringIO
        from contextlib import redirect_stdout

        buffer = StringIO()
        with redirect_stdout(buffer):
            main(
                [
                    "provision",
                    "--count",
                    "10",
                    "--csv",
                    str(self.csv),
                    "--registry",
                    str(self.registry),
                ]
            )
        text = buffer.getvalue()
        row = read_csv(self.csv)[email_for(1)]
        self.assertNotIn(row[0], text)
        self.assertNotIn(row[1], text)
        lines = self.csv.read_text(encoding="utf-8").splitlines()
        self.assertEqual("email,password,token", lines[0])
        parts = lines[1].split(",", 2)
        self.assertEqual(3, len(parts))
        self.assertTrue(parts[2])

    def test_production_database_is_refused_without_opening_it(self):
        _reset_engine()
        os.environ["DATABASE_URL"] = (
            "postgresql+psycopg://user:secret@127.0.0.1:5432/" + BLOCKED_DATABASES[0]
        )
        try:
            with self.assertRaises(SystemExit):
                provision(10, self.csv, self.registry, False)
            self.assertIsNone(database_module._engine)
            self.assertIn(BLOCKED_DATABASES[0], database_target())
        finally:
            os.environ["DATABASE_URL"] = "sqlite://"
            _reset_engine()

    def test_sqlite_url_ignores_production_db_name_and_matches_engine(self):
        os.environ["DATABASE_URL"] = "sqlite://"
        os.environ["DB_NAME"] = BLOCKED_DATABASES[0]
        _reset_engine()
        initialize()
        opened = database_module.engine().url
        self.assertTrue(str(opened).startswith("sqlite"))
        self.assertEqual("sqlite://", database_target())
        self.assertNotIn(BLOCKED_DATABASES[0], database_target())
        provision(10, self.csv, self.registry, False)
        self.assertEqual(10, len(read_csv(self.csv)))

    def test_full_suite_passes_with_production_db_name(self):
        if os.environ.get("JMETER_DEPLOY_REPRO") == "1":
            return
        env = os.environ.copy()
        env["DATABASE_URL"] = "sqlite://"
        env["ADMIN_ENABLED"] = "0"
        env["DB_NAME"] = BLOCKED_DATABASES[0]
        env["JMETER_DEPLOY_REPRO"] = "1"
        completed = subprocess.run(
            [sys.executable, "-m", "unittest", "discover", "-s", "tests"],
            cwd=str(Path(__file__).resolve().parents[1]),
            env=env,
            capture_output=True,
            text=True,
        )
        if completed.returncode != 0:
            sys.stdout.write(completed.stdout[-4000:])
            sys.stderr.write(completed.stderr[-4000:])
        self.assertEqual(0, completed.returncode)
        self.assertIn("OK", completed.stderr)

    def test_mail_is_not_used(self):
        from unittest.mock import patch

        with patch("user_auth.send_otp_email", side_effect=AssertionError("mail")):
            provision(10, self.csv, self.registry, False)


def select_active(email: str):
    return (
        select(AccountSession)
        .join(Account, Account.id == AccountSession.account_id)
        .where(Account.login_email == email, AccountSession.revoked_at.is_(None))
    )


def select_all(email: str):
    return (
        select(AccountSession)
        .join(Account, Account.id == AccountSession.account_id)
        .where(Account.login_email == email)
    )


class FilePermissionTests(unittest.TestCase):
    def test_owner_read_only_on_windows(self):
        if os.name != "nt":
            self.skipTest("Windows ACL")
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "users.csv"
            path.write_text("email,password,token\n", encoding="utf-8")
            owner_read_only(path)
            self._assert_owner_only(path)

    def _assert_owner_only(self, path: Path):
        JmeterAccountTests._assert_owner_only(self, path)


def _assert_owner_only(self, path: Path):
    if os.name != "nt":
        self.assertEqual(0o600, path.stat().st_mode & 0o777)
        return
    completed = subprocess.run(
        ["icacls", str(path)],
        check=True,
        capture_output=True,
        text=True,
    )
    listing = completed.stdout.lower()
    self.assertNotIn("everyone:", listing)
    self.assertNotIn("users:", listing)
    self.assertIn(os.environ["USERNAME"].lower(), listing)


JmeterAccountTests._assert_owner_only = _assert_owner_only
FilePermissionTests._assert_owner_only = _assert_owner_only


if __name__ == "__main__":
    unittest.main()
