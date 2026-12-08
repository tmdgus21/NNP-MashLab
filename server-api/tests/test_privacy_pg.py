"""Auth purge, statutory audit, and review OTP on isolated local PostgreSQL.

Skipped unless SCHEDULE_PG_URL points at localhost. Refuses a production database name.
"""
from __future__ import annotations

import os
import secrets
import unittest
from datetime import timedelta
from pathlib import Path
from unittest.mock import patch

PG_URL = os.environ.get("SCHEDULE_PG_URL", "")


def _local_pg(url: str) -> bool:
    if "127.0.0.1" not in url and "localhost" not in url:
        return False
    if "potato_server" in url or "mashpotato" in url:
        return False
    return True


@unittest.skipUnless(PG_URL and _local_pg(PG_URL), "isolated local SCHEDULE_PG_URL required")
class PrivacyPostgresTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls._prev = os.environ.get("DATABASE_URL")
        os.environ["DATABASE_URL"] = PG_URL
        os.environ["ADMIN_ENABLED"] = "0"
        os.environ["APP_SESSION_SECRET"] = "isolated-test-secret-not-for-production"
        from alembic import command
        from alembic.config import Config
        from sqlalchemy import create_engine, text

        engine = create_engine(PG_URL)
        with engine.begin() as connection:
            connection.execute(text("DROP SCHEMA public CASCADE"))
            connection.execute(text("CREATE SCHEMA public"))
        engine.dispose()
        root = Path(__file__).resolve().parents[1]
        command.upgrade(Config(str(root / "alembic.v21.ini")), "head")
        import database as database_module

        database_module._engine = None

    @classmethod
    def tearDownClass(cls):
        import database as database_module

        database_module._engine = None
        if cls._prev is None:
            os.environ.pop("DATABASE_URL", None)
        else:
            os.environ["DATABASE_URL"] = cls._prev

    def setUp(self):
        import database as database_module
        from database import initialize

        database_module._engine = None
        initialize()
        self.password = "long-enough-password"

    def tearDown(self):
        import database as database_module

        previous = database_module._engine
        database_module._engine = None
        if previous is not None:
            previous.dispose()

    def test_purge_drops_spent_rows_and_keeps_the_hour_window(self):
        from database import Account, now, session
        from models import AccountSession, PasswordResetToken, UserAuthChallenge
        from user_auth import purge_expired_auth_records

        moment = now()
        with session() as db, db.begin():
            account = Account(
                login_email=f"purge-{secrets.token_hex(4)}@example.test",
                password_hash="x" * 32,
                nickname="정리",
            )
            db.add(account)
            db.flush()
            recent = UserAuthChallenge(
                email=account.login_email,
                purpose="LOGIN",
                challenge=secrets.token_urlsafe(32),
                code_digest="a" * 64,
                password_hash=None,
                expires_at=moment + timedelta(minutes=5),
                sent_at=moment - timedelta(minutes=10),
                used_at=None,
                attempt_count=0,
                max_attempts=5,
            )
            stale = UserAuthChallenge(
                email=f"stale-{secrets.token_hex(4)}@example.test",
                purpose="LOGIN",
                challenge=secrets.token_urlsafe(32),
                code_digest="b" * 64,
                password_hash=None,
                expires_at=moment - timedelta(hours=2) + timedelta(minutes=5),
                sent_at=moment - timedelta(hours=2),
                used_at=None,
                attempt_count=0,
                max_attempts=5,
            )
            expired_session = AccountSession(
                account_id=account.id,
                token_hash="c" * 64,
                expires_at=moment - timedelta(minutes=1),
                revoked_at=None,
            )
            live_session = AccountSession(
                account_id=account.id,
                token_hash="e" * 64,
                expires_at=moment + timedelta(days=30),
                revoked_at=None,
            )
            spent_reset = PasswordResetToken(
                account_id=account.id,
                token_hash="d" * 64,
                created_at=moment - timedelta(minutes=20),
                expires_at=moment + timedelta(minutes=5),
                used_at=moment,
            )
            live_reset = PasswordResetToken(
                account_id=account.id,
                token_hash="f" * 64,
                created_at=moment,
                expires_at=moment + timedelta(minutes=10),
                used_at=None,
            )
            db.add_all([recent, stale, expired_session, live_session, spent_reset, live_reset])
            kept = recent.challenge
            stale_email = stale.email
        result = purge_expired_auth_records()
        self.assertGreaterEqual(result["challenges"], 1)
        self.assertGreaterEqual(result["reset_tokens"], 1)
        self.assertGreaterEqual(result["sessions"], 1)
        from sqlalchemy import select

        with session() as db:
            self.assertIsNotNone(
                db.scalar(select(UserAuthChallenge).where(UserAuthChallenge.challenge == kept))
            )
            self.assertIsNone(
                db.scalar(select(UserAuthChallenge).where(UserAuthChallenge.email == stale_email))
            )
            self.assertIsNone(
                db.scalar(select(AccountSession).where(AccountSession.token_hash == "c" * 64))
            )
            self.assertIsNotNone(
                db.scalar(select(AccountSession).where(AccountSession.token_hash == "e" * 64))
            )
            self.assertIsNone(
                db.scalar(
                    select(PasswordResetToken).where(PasswordResetToken.token_hash == "d" * 64)
                )
            )
            self.assertIsNotNone(
                db.scalar(
                    select(PasswordResetToken).where(PasswordResetToken.token_hash == "f" * 64)
                )
            )

    def test_statutory_audit_signature_and_retention(self):
        from database import Account, now, session
        from admin import security as sec
        from admin.models import Audit

        with session() as db, db.begin():
            account = Account(
                login_email=f"audit-{secrets.token_hex(4)}@example.test",
                password_hash="x" * 32,
                nickname="감사",
                account_type="ADMIN",
                admin_role="SUPER_ADMIN",
            )
            db.add(account)
            db.flush()
            fresh = sec.log(
                db,
                account.id,
                "privacy.access",
                "rooms",
                "개인정보 조회: 모임 목록",
                source_ip="198.51.100.20",
                target_type="room",
            )
            old_access = sec.log(
                db,
                account.id,
                "privacy.access",
                "old",
                "개인정보 조회: 모임 목록",
                source_ip="198.51.100.21",
                target_type="room",
            )
            old_access.occurred_at = now() - timedelta(days=367)
            old_permission = sec.log(
                db,
                "server-operator",
                "account.create",
                account.id,
                "운영자 계정 부여 실행=CLI",
                source_ip="cli",
            )
            self.assertIn("실행=CLI", old_permission.reason)
            self.assertIn("ip=cli", old_permission.reason)
            old_permission.occurred_at = now() - timedelta(days=1100)
            kept_other = sec.log(
                db,
                account.id,
                "room.disable",
                "room-kept",
                "모임 중지",
                source_ip="198.51.100.22",
            )
            fresh.reason = fresh.reason.replace("모임 목록", "바뀐 목록")
            ids = {
                "fresh": fresh.id,
                "old_access": old_access.id,
                "old_permission": old_permission.id,
                "other": kept_other.id,
            }
        result = sec.purge_expired_statutory_audit_logs()
        self.assertGreaterEqual(result["access"], 1)
        self.assertGreaterEqual(result["permission"], 1)
        with session() as db:
            self.assertIsNone(db.get(Audit, ids["old_access"]))
            self.assertIsNone(db.get(Audit, ids["old_permission"]))
            other = db.get(Audit, ids["other"])
            fresh_row = db.get(Audit, ids["fresh"])
            self.assertIsNotNone(other)
            self.assertIsNotNone(fresh_row)
            floor, claimed = sec.audit_context(db)
            self.assertEqual(
                "mismatch",
                sec.inspect_audit(fresh_row, floor, claimed)["integrity"],
            )
            self.assertEqual("ok", sec.inspect_audit(other, floor, claimed)["integrity"])
            self.assertIn("모임 중지", other.reason)

    def test_review_login_code_and_untrusted_header(self):
        import review_otp
        from fastapi.testclient import TestClient
        from main import app

        review_otp.reset_state()
        email = "review-a@example.test"
        codes = []
        client = TestClient(app, base_url="https://testserver")
        try:
            with patch.dict(
                os.environ,
                {
                    "REVIEW_OTP_ENABLED": "1",
                    "REVIEW_OTP_EMAILS": "review-a@example.test,review-b@example.test",
                    "REVIEW_OTP_KEY": "review-access-key-24chars",
                    "ADMIN_TRUSTED_PROXY_CIDRS": "",
                },
            ), patch(
                "user_auth.send_otp_email",
                side_effect=lambda address, code, **kwargs: codes.append((address, code)),
            ):
                started = client.post(
                    "/v1/auth/register",
                    json={"email": email, "password": self.password},
                )
                self.assertEqual(201, started.status_code, started.text)
                verified = client.post(
                    "/v1/auth/register/verify",
                    json={"challenge": started.json()["challenge"], "code": codes[-1][1]},
                )
                self.assertEqual(200, verified.status_code, verified.text)
                login = client.post(
                    "/v1/auth/login",
                    json={"email": email, "password": self.password},
                )
                self.assertEqual(200, login.status_code, login.text)
                login_code = codes[-1][1]
                review_otp.note_login_code("person@example.test", "246801")
                shown = client.post(
                    "/review/otp",
                    data={"key": "review-access-key-24chars"},
                )
                self.assertEqual(200, shown.status_code, shown.text)
                self.assertIn(login_code, shown.text)
                self.assertNotIn("246801", shown.text)
                self.assertNotIn(self.password, shown.text)
                plain = TestClient(app, base_url="http://testserver")
                try:
                    hidden = plain.get(
                        "/review/otp", headers={"X-Forwarded-Proto": "https"}
                    )
                    self.assertEqual(404, hidden.status_code)
                finally:
                    plain.close()
        finally:
            client.close()
            review_otp.reset_state()
