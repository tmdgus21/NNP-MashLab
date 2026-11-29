"""Q13: rooms without a schedule collection stay readable, and only the owner can delete them."""
import os
import unittest

os.environ["DATABASE_URL"] = "sqlite://"
os.environ["ADMIN_ENABLED"] = "0"

import database as database_module

database_module._engine = None

from fastapi.testclient import TestClient

from database import initialize, session
from main import app
from workflow import join_meeting, new_meeting
from workflow_models import CreateMeeting, JoinMeeting

CONFIG = {
    "title": "기존 모임",
    "name": "방장",
    "dates": ["2026-10-17"],
    "roles": ["진행"],
    "duration": 60,
    "windowStart": 540,
    "windowEnd": 720,
}


class LegacyMeetingAccessTests(unittest.TestCase):
    def setUp(self):
        previous = database_module._engine
        database_module._engine = None
        if previous is not None:
            previous.dispose()
        os.environ["DATABASE_URL"] = "sqlite://"
        os.environ["ADMIN_ENABLED"] = "0"
        initialize()
        self.client = TestClient(app)
        with session() as db, db.begin():
            self.host = new_meeting(db, CreateMeeting.model_validate(CONFIG))
            self.guest = join_meeting(
                JoinMeeting(code=self.host["meeting"]["code"], name="참여자"),
                db,
            )
        self.room_id = self.host["meeting"]["id"]

    def tearDown(self):
        self.client.close()
        previous = database_module._engine
        database_module._engine = None
        if previous is not None:
            previous.dispose()
        os.environ["ADMIN_ENABLED"] = "0"

    def test_public_role_create_and_named_join_are_closed(self):
        created = self.client.post("/v1/meetings", json=CONFIG)
        self.assertEqual(created.status_code, 409, created.text)
        joined = self.client.post(
            "/v1/meetings/join",
            json={"code": self.host["meeting"]["code"], "name": "새참여자"},
        )
        self.assertEqual(joined.status_code, 409, joined.text)
        self.assertEqual(self.client.post("/rooms", json={}).status_code, 404)
        self.assertEqual(self.client.post("/ai/parse-condition", json={"text": "기록"}).status_code, 404)

    def test_member_can_read_and_only_owner_can_delete(self):
        host_headers = {"Authorization": "Bearer " + self.host["token"]}
        guest_headers = {"Authorization": "Bearer " + self.guest["token"]}
        view = self.client.get(f"/v1/meetings/{self.room_id}", headers=guest_headers)
        self.assertEqual(view.status_code, 200, view.text)
        body = view.json()
        self.assertEqual(body["id"], self.room_id)
        self.assertEqual(body["code"], self.host["meeting"]["code"])
        denied = self.client.request(
            "DELETE",
            f"/v1/meetings/{self.room_id}",
            headers=guest_headers,
            json={"expectedRevision": body["revision"]},
        )
        self.assertEqual(denied.status_code, 403, denied.text)
        still = self.client.get(f"/v1/meetings/{self.room_id}", headers=guest_headers)
        self.assertEqual(still.status_code, 200, still.text)
        deleted = self.client.request(
            "DELETE",
            f"/v1/meetings/{self.room_id}",
            headers=host_headers,
            json={"expectedRevision": body["revision"]},
        )
        self.assertEqual(deleted.status_code, 200, deleted.text)
        self.assertTrue(deleted.json()["deleted"])
        gone = self.client.get(f"/v1/meetings/{self.room_id}", headers=host_headers)
        self.assertEqual(gone.status_code, 410, gone.text)


if __name__ == "__main__":
    unittest.main()
