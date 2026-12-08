"""GET / serves the Potato Meet landing page (server-api/landing/index.html)."""
import os
import unittest

os.environ["DATABASE_URL"] = "sqlite://"
os.environ["ADMIN_ENABLED"] = "0"
import database as database_module
database_module._engine = None

from fastapi.testclient import TestClient

import main
from main import app


class LandingPageTests(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)

    def test_root_serves_landing_html(self):
        self.assertTrue(main.LANDING_PAGE.is_file())
        response = self.client.get("/")
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.headers["content-type"].startswith("text/html"))
        self.assertIn("<title>Potato Meet", response.text)
        self.assertIn("바로 체험하기", response.text)
        self.assertIn("/downloads/potato-meet.apk", response.text)
        self.assertNotIn("qr_2.png", response.text)
        self.assertNotIn("qrCodeBox", response.text)
        self.assertIn("mobile-access-banner", response.text)
        self.assertIn("모바일에서 접속하기", response.text)
        self.assertIn("oranganman.site", response.text)
        self.assertIn('aria-label="https://oranganman.site/ 로 이동하는 QR 코드"', response.text)
        self.assertIn("<svg", response.text)
        chaos = response.text.find('id="chatChaos"')
        film = response.text.find('id="adFilm"')
        eight = response.text.find('id="eightScreens"')
        self.assertTrue(0 <= chaos < film < eight)
        self.assertIn("gSvpirkRCHw", response.text)
        self.assertIn("https://www.youtube.com/watch?v=gSvpirkRCHw", response.text)
        self.assertIn("aspect-ratio: 16 / 9", response.text)
        self.assertIn('id="adFilmPlay"', response.text)
        self.assertNotIn("<iframe", response.text)
        self.assertIn('href="/privacy"', response.text)
        self.assertNotIn('href="/review', response.text)

    def test_privacy_page(self):
        response = self.client.get("/privacy")
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.headers["content-type"].startswith("text/html"))
        self.assertIn("개인정보처리방침", response.text)
        self.assertIn("이메일", response.text)
        self.assertIn("argon2", response.text)
        self.assertIn("5분", response.text)
        self.assertIn("30일", response.text)
        self.assertIn("14일", response.text)
        self.assertIn("smtp.gmail.com", response.text)
        self.assertIn("0121007@naver.com", response.text)
        self.assertIn("송승현", response.text)
        self.assertIn("Vultr", response.text)
        self.assertIn("대한민국 서울", response.text)
        self.assertIn("관리자 기능은 운영 서버에서 켜져 있습니다", response.text)
        self.assertIn("탈퇴한 사용자", response.text)
        self.assertIn("1시간이 지나면", response.text)
        self.assertIn("일반 계정 2개", response.text)
        self.assertIn("기본으로 꺼져", response.text)
        self.assertIn("나라 밖", response.text)
        self.assertIn("1년 이상", response.text)
        self.assertIn("366일", response.text)
        self.assertIn("1098일", response.text)
        self.assertIn("integrity", response.text)
        self.assertIn("missing", response.text)
        self.assertIn("cli", response.text)
        self.assertNotIn("서명을 지운 행은 legacy와 구분되지 않습니다", response.text)
        self.assertIn("30일 삭제를 적용하지 않습니다", response.text)
        self.assertNotIn("보관하는 기록은 현재 없고", response.text)
        self.assertNotIn("<iframe", response.text)

    def test_root_head(self):
        self.assertEqual(self.client.head("/").status_code, 200)

    def test_api_routes_untouched(self):
        self.assertEqual(self.client.get("/openapi.json").status_code, 200)
        self.assertEqual(self.client.get("/v1/time").status_code, 200)
        self.assertEqual(self.client.get("/metrics").status_code, 200)
        self.assertEqual(self.client.get("/docs").status_code, 200)
        self.assertEqual(self.client.get("/join", params={"code": "INVALID1"}).status_code, 422)
        self.assertEqual(self.client.get("/qr_2.png").status_code, 404)


if __name__ == "__main__":
    unittest.main()
