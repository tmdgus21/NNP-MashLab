"""Review OTP page stays off, shows only two login codes, and does not log secrets."""
import logging
import os
import unittest
from datetime import timedelta
from unittest.mock import patch

os.environ["DATABASE_URL"] = "sqlite://"
os.environ["ADMIN_ENABLED"] = "0"
import database as database_module

database_module._engine = None
from fastapi.testclient import TestClient

from database import initialize, now
import review_otp
from main import app


EMAILS = "review-a@example.test,review-b@example.test"
KEY = "review-access-key-24chars"
# Keep the suite off unless a test turns the page on. Deploy containers may
# inherit REVIEW_OTP_* from the host .env.database.
_ISOLATED_ENV = {
    "DATABASE_URL": "sqlite://",
    "ADMIN_ENABLED": "0",
    "REVIEW_OTP_ENABLED": "0",
    "REVIEW_OTP_EMAILS": "",
    "REVIEW_OTP_KEY": "",
    "ADMIN_TRUSTED_PROXY_CIDRS": "",
}


class ReviewOtpTests(unittest.TestCase):
    def setUp(self):
        self.env = patch.dict(os.environ, _ISOLATED_ENV, clear=False)
        self.env.start()
        previous = database_module._engine
        database_module._engine = None
        if previous is not None:
            previous.dispose()
        initialize()
        review_otp.reset_state()
        self.client = TestClient(app, base_url="https://testserver")
        self.codes = []
        self.mail = patch(
            "user_auth.send_otp_email",
            side_effect=lambda email, code, **kwargs: self.codes.append(code),
        )
        self.mail.start()

    def tearDown(self):
        self.mail.stop()
        self.client.close()
        review_otp.reset_state()
        previous = database_module._engine
        database_module._engine = None
        if previous is not None:
            previous.dispose()
        self.env.stop()

    def _enable(self, emails=EMAILS, key=KEY):
        return patch.dict(
            os.environ,
            {
                "REVIEW_OTP_ENABLED": "1",
                "REVIEW_OTP_EMAILS": emails,
                "REVIEW_OTP_KEY": key,
            },
        )

    def test_disabled_and_incomplete_config_are_not_found(self):
        hidden = self.client.get("/review/otp")
        self.assertEqual(404, hidden.status_code)
        self.assertNotIn("접근키", hidden.text)
        self.assertEqual("no-store", hidden.headers["cache-control"])
        with self._enable(emails="only-one@example.test"):
            self.assertEqual(404, self.client.get("/review/otp").status_code)
        with self._enable(emails="a@example.test,a@example.test"):
            self.assertEqual(404, self.client.get("/review/otp").status_code)
        with self._enable(key="short-key"):
            self.assertEqual(404, self.client.get("/review/otp").status_code)

    def test_http_is_hidden_and_wrong_key_is_not_echoed(self):
        with self._enable():
            plain = TestClient(app, base_url="http://testserver")
            try:
                self.assertEqual(404, plain.get("/review/otp").status_code)
            finally:
                plain.close()
            review_otp.note_login_code("review-a@example.test", "135790")
            wrong = "not-the-real-review-key-0000"
            denied = self.client.post("/review/otp", data={"key": wrong})
            self.assertEqual(401, denied.status_code)
            self.assertNotIn(wrong, denied.text)
            self.assertNotIn("135790", denied.text)
            self.assertEqual("no-store", denied.headers["cache-control"])
            self.assertIn("default-src 'none'", denied.headers["content-security-policy"])

    def test_login_code_for_two_accounts_expires_and_is_not_logged(self):
        password = "long-enough-password"
        records = []

        class Capture(logging.Handler):
            def emit(self, record):
                records.append(record.getMessage())

        handler = Capture()
        root = logging.getLogger()
        root.addHandler(handler)
        try:
            with self._enable():
                form = self.client.get("/review/otp")
                self.assertEqual(200, form.status_code)
                self.assertIn("접근키", form.text)
                self.assertNotIn("review-a@example.test", form.text)
                self._register_and_login("review-a@example.test", password)
                register_code, login_code = self.codes[-2], self.codes[-1]
                self.client.post(
                    "/v1/auth/password-reset/request",
                    json={"email": "review-a@example.test"},
                )
                reset_code = self.codes[-1]
                shown = self.client.post("/review/otp", data={"key": KEY})
                self.assertEqual(200, shown.status_code, shown.text)
                self.assertIn(login_code, shown.text)
                self.assertIn("review-b@example.test", shown.text)
                self.assertIn("발송된 인증번호가 없습니다.", shown.text)
                self.assertNotIn(password, shown.text)
                self.assertNotIn(KEY, shown.text)
                if register_code != login_code:
                    self.assertNotIn(register_code, shown.text)
                if reset_code != login_code:
                    self.assertNotIn(reset_code, shown.text)
                review_otp.note_login_code("other@example.test", "246801")
                self.assertNotIn("246801", self.client.post("/review/otp", data={"key": KEY}).text)
                review_otp._CODES["review-a@example.test"] = (
                    login_code,
                    now() - timedelta(seconds=1),
                )
                expired = self.client.post("/review/otp", data={"key": KEY})
                self.assertNotIn(login_code, expired.text)
        finally:
            root.removeHandler(handler)
        for message in records:
            self.assertNotIn(KEY, message)
            self.assertNotIn(password, message)

    def test_untrusted_client_cannot_spoof_proxy_headers(self):
        with self._enable(), patch.dict(os.environ, {"ADMIN_TRUSTED_PROXY_CIDRS": ""}):
            plain = TestClient(app, base_url="http://testserver")
            public = TestClient(app, base_url="http://testserver", client=("203.0.113.8", 50000))
            try:
                self.assertEqual(
                    404,
                    plain.get("/review/otp", headers={"X-Forwarded-Proto": "https"}).status_code,
                )
                self.assertEqual(
                    404,
                    plain.get(
                        "/review/otp", headers={"X-Forwarded-Proto": "https,http"}
                    ).status_code,
                )
                self.assertEqual(
                    404,
                    public.get(
                        "/review/otp", headers={"X-Forwarded-Proto": "https"}
                    ).status_code,
                )
            finally:
                plain.close()
                public.close()
            for _ in range(10):
                self.assertEqual(
                    401,
                    self.client.post("/review/otp", data={"key": "x" * 24}).status_code,
                )
            blocked = self.client.post(
                "/review/otp",
                data={"key": "x" * 24},
                headers={"X-Admin-Client-IP": "203.0.113.9"},
            )
            self.assertEqual(429, blocked.status_code)
            self.assertNotIn(KEY, blocked.text)

    def test_private_peer_without_cidr_is_not_trusted(self):
        with self._enable(), patch.dict(os.environ, {"ADMIN_TRUSTED_PROXY_CIDRS": ""}):
            proxy = TestClient(app, base_url="http://testserver", client=("172.19.0.7", 50000))
            try:
                hidden = proxy.get("/review/otp", headers={"X-Forwarded-Proto": "https"})
                self.assertEqual(404, hidden.status_code)
            finally:
                proxy.close()

    def test_trusted_proxy_keeps_https_and_separate_rate_limits(self):
        with self._enable(), patch.dict(os.environ, {"ADMIN_TRUSTED_PROXY_CIDRS": "172.19.0.7/32"}):
            proxy = TestClient(app, base_url="http://testserver", client=("172.19.0.7", 50000))
            neighbor = TestClient(app, base_url="http://testserver", client=("172.19.0.2", 50000))
            try:
                self.assertEqual(
                    404,
                    neighbor.get("/review/otp", headers={"X-Forwarded-Proto": "https"}).status_code,
                )
                opened = proxy.get("/review/otp", headers={"X-Forwarded-Proto": "https"})
                self.assertEqual(200, opened.status_code, opened.text)
                self.assertEqual(
                    404,
                    proxy.get("/review/otp", headers={"X-Forwarded-Proto": "http"}).status_code,
                )
                forwarded = {
                    "X-Forwarded-Proto": "https",
                    "X-Admin-Client-IP": "198.51.100.10",
                }
                for _ in range(10):
                    self.assertEqual(
                        401,
                        proxy.post("/review/otp", data={"key": "x" * 24}, headers=forwarded).status_code,
                    )
                self.assertEqual(
                    429,
                    proxy.post("/review/otp", data={"key": "x" * 24}, headers=forwarded).status_code,
                )
                other = dict(forwarded, **{"X-Admin-Client-IP": "198.51.100.11"})
                self.assertEqual(
                    401,
                    proxy.post("/review/otp", data={"key": "x" * 24}, headers=other).status_code,
                )
            finally:
                proxy.close()
                neighbor.close()
            with patch.dict(os.environ, {"ADMIN_TRUSTED_PROXY_CIDRS": "10.0.0.0/8"}):
                outside = TestClient(
                    app, base_url="http://testserver", client=("172.19.0.2", 50000)
                )
                inside = TestClient(
                    app, base_url="http://testserver", client=("10.1.0.4", 50000)
                )
                try:
                    self.assertEqual(
                        404,
                        outside.get(
                            "/review/otp", headers={"X-Forwarded-Proto": "https"}
                        ).status_code,
                    )
                    self.assertEqual(
                        200,
                        inside.get(
                            "/review/otp", headers={"X-Forwarded-Proto": "https"}
                        ).status_code,
                    )
                finally:
                    outside.close()
                    inside.close()

    def test_access_is_rate_limited(self):
        with self._enable():
            for _ in range(10):
                self.assertEqual(401, self.client.post("/review/otp", data={"key": "x" * 24}).status_code)
            blocked = self.client.post("/review/otp", data={"key": KEY})
            self.assertEqual(429, blocked.status_code)
            self.assertNotIn(KEY, blocked.text)
            self.assertEqual("no-store", blocked.headers["cache-control"])

    def _register_and_login(self, email, password):
        started = self.client.post(
            "/v1/auth/register",
            json={"email": email, "password": password},
        )
        self.assertEqual(201, started.status_code, started.text)
        verified = self.client.post(
            "/v1/auth/register/verify",
            json={"challenge": started.json()["challenge"], "code": self.codes[-1]},
        )
        self.assertEqual(200, verified.status_code, verified.text)
        login = self.client.post(
            "/v1/auth/login",
            json={"email": email, "password": password},
        )
        self.assertEqual(200, login.status_code, login.text)
