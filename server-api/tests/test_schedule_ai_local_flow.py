"""AI summary flows on an isolated local Postgres. Never a production database."""
from __future__ import annotations

import json
import os
import unittest
from datetime import datetime, timedelta

PG_URL = os.environ.get("SCHEDULE_PG_URL", "")


def _local_only(url: str) -> bool:
    if "127.0.0.1" not in url and "localhost" not in url:
        return False
    lowered = url.lower()
    return "potato_server" not in lowered and "mashpotato" not in lowered


@unittest.skipUnless(PG_URL and _local_only(PG_URL), "isolated local SCHEDULE_PG_URL required")
class LocalAiFlowTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.environ["DATABASE_URL"] = PG_URL
        os.environ["ADMIN_ENABLED"] = "0"
        os.environ.setdefault("APP_SESSION_SECRET", "local-ai-flow-secret")
        from pathlib import Path

        from alembic import command
        from alembic.config import Config
        from sqlalchemy import create_engine, text

        root = Path(__file__).resolve().parents[1]
        eng = create_engine(PG_URL)
        with eng.begin() as conn:
            conn.execute(text("DROP SCHEMA public CASCADE"))
            conn.execute(text("CREATE SCHEMA public"))
        eng.dispose()
        command.upgrade(Config(str(root / "alembic.v21.ini")), "head")
        import database as database_module

        database_module._engine = None

    def test_success_failure_omitted_cons_and_later_ranks(self):
        import asyncio
        import secrets

        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from sqlalchemy import select

        from database import session
        from db_v21.base import uid
        from db_v21.models.room import Room, RoomMember
        from db_v21.models.schedule import (
            ScheduleCandidate,
            ScheduleCandidateMember,
            ScheduleCollection,
            ScheduleRun,
        )
        from qwen_client import QwenTimeout
        from schedule import ai_summary as summary_mod
        from schedule import service as svc
        from schedule.constants import SEOUL
        from schedule.router import router as schedule_router
        from schedule.timeutil import ceil_to_slot
        from tests.auth_helpers import auth_headers, set_nickname
        from user_auth import router as auth_router

        def good_answer(facts):
            first = facts["candidates"][0]
            answer = {
                "summary": (
                    f"{first['date']} {first['time']}을 추천합니다. "
                    f"{facts.get('rank_reason', '참여 가능한 일정')}으로, "
                    f"{first['attendance']}할 수 있어요."
                ),
                "comparison": [
                    {
                        "rank": c["rank"],
                        "pros": list(c["hints"]["pros"]),
                        "cons": list(c["hints"]["cons"]),
                    }
                    for c in facts["candidates"]
                ],
            }
            return json.dumps(answer, ensure_ascii=False)

        summary_mod._background_enabled = False
        app = FastAPI()
        app.include_router(auth_router)
        app.include_router(schedule_router)
        client = TestClient(app)

        def reg(prefix):
            return auth_headers(
                client, email=f"{prefix}-{secrets.token_hex(3)}@example.test"
            )

        h1, h2 = reg("ai1"), reg("ai2")
        set_nickname(client, h1, "감자")
        set_nickname(client, h2, "고구마")
        today = datetime.now(SEOUL).date()
        created = client.post(
            "/v1/meetings",
            headers=h1,
            json={
                "title": "AI로컬검증",
                "nickname": "감자",
                "startDate": today.isoformat(),
                "endDate": (today + timedelta(days=3)).isoformat(),
            },
        )
        self.assertEqual(201, created.status_code, created.text)
        mid = created.json()["id"]
        cid = created.json()["collectionId"]
        joined = client.post(
            "/v1/meetings/join",
            headers=h2,
            json={"code": created.json()["code"], "nickname": "고구마"},
        )
        self.assertEqual(201, joined.status_code, joined.text)

        now = datetime.now(SEOUL)
        start = ceil_to_slot(now + timedelta(hours=5))
        later = ceil_to_slot(start + timedelta(hours=4))
        with session() as db, db.begin():
            room = db.get(Room, mid)
            col = db.get(ScheduleCollection, cid)
            col.scope_starts_at = ceil_to_slot(
                now.replace(hour=0, minute=0, second=0, microsecond=0)
            )
            col.scope_ends_at = later + timedelta(hours=3)
            members = {
                m.nickname: m
                for m in db.scalars(select(RoomMember).where(RoomMember.room_id == mid))
            }
            for who in ("감자", "고구마"):
                svc.submit_response(
                    db,
                    room,
                    members[who],
                    cid,
                    [(start, start + timedelta(hours=2)), (later, later + timedelta(hours=2))],
                    now=now,
                )
            db.get(ScheduleCollection, cid).grace_until = now - timedelta(seconds=1)
        svc.sweep(now=now)

        with session() as db:
            run = db.scalar(select(ScheduleRun).where(ScheduleRun.room_id == mid))
            run_id = run.id
            room_id = run.room_id

        async def succeed(_run_id, payload):
            return good_answer(payload["facts"])

        summary_mod._summary_client = succeed
        asyncio.run(summary_mod.fill_ai_summary(run_id))
        ok = client.get(f"/v1/meetings/{mid}/candidates", headers=h1)
        self.assertEqual(200, ok.status_code, ok.text)
        body = ok.json()
        self.assertIn("추천합니다", body["aiSummary"])
        self.assertEqual(len(body["candidates"]), len(body["aiComparison"]))
        self.assertTrue(all(item["pros"] for item in body["aiComparison"]))

        with session() as db, db.begin():
            db.get(ScheduleRun, run_id).ai_summary = None

        async def boom(_run_id, _payload):
            raise QwenTimeout()

        summary_mod._summary_client = boom
        asyncio.run(summary_mod.fill_ai_summary(run_id))
        with session() as db:
            self.assertIsNone(db.get(ScheduleRun, run_id).ai_summary)
        failed = client.get(f"/v1/meetings/{mid}/candidates", headers=h1).json()
        self.assertIsNone(failed["aiSummary"])
        self.assertEqual(len(failed["candidates"]), len(failed["aiComparison"]))
        self.assertTrue(all(item["pros"] for item in failed["aiComparison"]))

        with session() as db, db.begin():
            db.get(ScheduleRun, run_id).ai_summary = None
        facts = summary_mod._load_summary_input(run_id)["facts"]
        parsed = json.loads(good_answer(facts))
        omitted = False
        for item in parsed["comparison"]:
            hints = next(c for c in facts["candidates"] if c["rank"] == item["rank"])["hints"]["cons"]
            if len(hints) >= 1:
                item["cons"] = [hints[0].replace(" ", "") + "입니다"]
                omitted = True
        self.assertTrue(omitted, facts)
        checked = summary_mod.validate_output(json.dumps(parsed, ensure_ascii=False), facts)
        for item, fact in zip(checked["comparison"], facts["candidates"]):
            self.assertEqual(fact["hints"]["cons"], item["cons"])
        with session() as db, db.begin():
            db.get(ScheduleRun, run_id).ai_summary = json.dumps(
                {"v": 2, **checked}, ensure_ascii=False
            )
        restored = client.get(f"/v1/meetings/{mid}/candidates", headers=h1).json()
        for item, fact in zip(restored["aiComparison"], facts["candidates"]):
            self.assertEqual(fact["hints"]["cons"], item["cons"])

        base = ceil_to_slot(now + timedelta(days=1, hours=6))
        with session() as db, db.begin():
            existing = list(
                db.scalars(
                    select(ScheduleCandidate)
                    .where(ScheduleCandidate.run_id == run_id)
                    .order_by(ScheduleCandidate.sort_order)
                )
            )
            member_ids = list(
                db.scalars(
                    select(ScheduleCandidateMember.room_member_id).where(
                        ScheduleCandidateMember.candidate_id == existing[0].id
                    )
                )
            )
            for offset in range(len(existing) + 1, 5):
                cand = ScheduleCandidate(
                    id=uid(),
                    run_id=run_id,
                    room_id=room_id,
                    starts_at=base + timedelta(hours=offset),
                    ends_at=base + timedelta(hours=offset + 2),
                    available_count=2,
                    sort_order=offset,
                )
                db.add(cand)
                db.flush()
                for member_id in member_ids:
                    db.add(
                        ScheduleCandidateMember(
                            candidate_id=cand.id, room_member_id=member_id
                        )
                    )
            stored = {
                "v": 2,
                "summary": checked["summary"],
                "comparison": [dict(checked["comparison"][0])],
            }
            stored["comparison"][0]["pros"] = ["저장된 장점"]
            db.get(ScheduleRun, run_id).ai_summary = json.dumps(stored, ensure_ascii=False)

        shown = client.get(f"/v1/meetings/{mid}/candidates", headers=h1).json()
        orders = [c["sortOrder"] for c in shown["candidates"]]
        self.assertEqual(orders, [c["sortOrder"] for c in shown["aiComparison"]])
        self.assertGreaterEqual(max(orders), 4)
        self.assertEqual(["저장된 장점"], shown["aiComparison"][0]["pros"])
        self.assertTrue(all(item["pros"] for item in shown["aiComparison"][1:]))
        if shown["status"] == "VOTING":
            voted = client.put(
                f"/v1/meetings/{mid}/votes/me",
                headers=h1,
                json={"candidateIds": []},
            )
            self.assertEqual(200, voted.status_code, voted.text)
