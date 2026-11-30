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
