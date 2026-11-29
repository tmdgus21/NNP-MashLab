"""Room lock scope: reads do not hold FOR UPDATE, due closes stay idempotent."""
from __future__ import annotations

import os
import statistics
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta

PG_URL = os.environ.get("SCHEDULE_PG_URL", "")
if not PG_URL:
    os.environ["DATABASE_URL"] = "sqlite://"
    os.environ["ADMIN_ENABLED"] = "0"


def _sqlstate(exc: BaseException) -> str | None:
    orig = getattr(exc, "orig", None)
    if orig is None and exc.__cause__ is not None:
        orig = getattr(exc.__cause__, "orig", exc.__cause__)
    return getattr(orig, "sqlstate", None) or getattr(orig, "pgcode", None)


def _is_deadlock(exc: BaseException) -> bool:
    if _sqlstate(exc) == "40P01":
        return True
    text = str(exc).lower()
    return "40p01" in text or "deadlock detected" in text


class RoomLockSqliteTests(unittest.TestCase):
    def setUp(self):
        os.environ["DATABASE_URL"] = "sqlite://"
        os.environ["ADMIN_ENABLED"] = "0"
        import database as database_module

        previous = database_module._engine
        database_module._engine = None
        if previous is not None:
            previous.dispose()
        from database import initialize

        initialize()
        from fastapi import FastAPI
        from fastapi.testclient import TestClient

        from schedule.router import router as schedule_router
        from user_auth import router as auth_router

        app = FastAPI()
        app.include_router(auth_router)
        app.include_router(schedule_router)
        self.client = TestClient(app)
        self.database_module = database_module

    def tearDown(self):
        self.client.close()
        previous = self.database_module._engine
        self.database_module._engine = None
        if previous is not None:
            previous.dispose()

    def _meeting(self):
        from schedule.timeutil import seoul_today
        from tests.auth_helpers import auth_headers, set_nickname

        today = seoul_today()
        headers = auth_headers(self.client)
        set_nickname(self.client, headers, "방장")
        created = self.client.post(
            "/v1/meetings",
            headers=headers,
            json={
                "title": "잠금",
                "selectedDates": [today.isoformat(), (today + timedelta(days=1)).isoformat()],
            },
        )
        self.assertEqual(201, created.status_code, created.text)
        return headers, created.json()

    def test_operational_error_log_has_sqlstate_and_path_only(self):
        import asyncio
        import logging

        from sqlalchemy.exc import OperationalError

        from main import database_error

        orig = Exception("Bearer secret-token")
        orig.sqlstate = "40P01"  # type: ignore[attr-defined]
        exc = OperationalError("SELECT secret-token FOR UPDATE", {"token": "secret-token"}, orig)

        class _URL:
            path = "/v1/meetings/room-1"

        class _Request:
            url = _URL()

        with self.assertLogs("main", level="WARNING") as captured:
            response = asyncio.run(database_error(_Request(), exc))
        self.assertEqual(503, response.status_code)
        line = "\n".join(captured.output)
        self.assertIn("path=/v1/meetings/room-1", line)
        self.assertIn("sqlstate=40P01", line)
        self.assertNotIn("secret-token", line)
        self.assertNotIn("FOR UPDATE", line)
        self.assertNotIn("SELECT", line)

    def test_open_read_takes_no_lock_and_no_extra_transaction(self):
        from sqlalchemy import event

        headers, meeting = self._meeting()
        engine = self.database_module.engine()
        statements: list[str] = []
        begins = {"n": 0}

        def on_begin(_conn):
            begins["n"] += 1

        def on_sql(_conn, _cursor, statement, _params, _context, _executemany):
            statements.append(statement)

        event.listen(engine, "begin", on_begin)
        event.listen(engine, "before_cursor_execute", on_sql)
        try:
            response = self.client.get(f"/v1/meetings/{meeting['id']}", headers=headers)
        finally:
            event.remove(engine, "begin", on_begin)
            event.remove(engine, "before_cursor_execute", on_sql)
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual(1, begins["n"])
        locked = [item for item in statements if "FOR UPDATE" in item.upper()]
        self.assertEqual([], locked)

    def test_submit_persists_all_unavailable(self):
        headers, meeting = self._meeting()
        response = self.client.put(
            f"/v1/meetings/{meeting['id']}/collections/{meeting['collectionId']}/response",
            headers=headers,
            json={"available": [], "allUnavailable": True},
        )
        self.assertEqual(200, response.status_code, response.text)
        body = response.json()
        self.assertTrue(body["mySubmitted"])
        self.assertEqual([], body["myAvailable"])

    def test_close_rechecks_deadline_after_lock(self):
        from database import session
        from db_v21.base import now as utc_now
        from db_v21.models.room import Room
        from db_v21.models.schedule import ScheduleCollection
        from schedule.service import close_collection_if_due, room_ids_due
        from schedule.timeutil import seoul_now

        _headers, meeting = self._meeting()
        with session() as db, db.begin():
            col = db.get(ScheduleCollection, meeting["collectionId"])
            col.closes_at = seoul_now(utc_now()) - timedelta(hours=1)
            before = db.get(Room, meeting["id"]).revision
        with session() as db, db.begin():
            due = room_ids_due(
                db, [meeting["id"]], utc_now(), collection=True, voting=False
            )
            self.assertEqual([meeting["id"]], due)
            col = db.get(ScheduleCollection, meeting["collectionId"])
            col.closes_at = seoul_now(utc_now()) + timedelta(hours=5)
            db.flush()
            self.assertFalse(close_collection_if_due(db, meeting["id"]))
            self.assertEqual(before, db.get(Room, meeting["id"]).revision)

    def test_separate_close_rolls_back_and_returns_the_session(self):
        from unittest.mock import patch

        from database import session
        from db_v21.base import now as utc_now
        from db_v21.models.room import Room
        from db_v21.models.schedule import ScheduleCollection
        from schedule import service as svc
        from schedule.timeutil import seoul_now

        _headers, meeting = self._meeting()
        with session() as db, db.begin():
            col = db.get(ScheduleCollection, meeting["collectionId"])
            col.closes_at = seoul_now(utc_now()) - timedelta(hours=1)
            before = db.get(Room, meeting["id"]).revision

        real = svc.close_collection_if_due

        def fail_after(db, room_id, now=None):
            real(db, room_id, now)
            raise RuntimeError("close failed")

        with patch.object(svc, "close_collection_if_due", side_effect=fail_after):
            with self.assertRaises(RuntimeError):
                svc._close_room_in_new_transaction(
                    meeting["id"], utc_now(), collection=True, voting=False
                )
        with session() as db, db.begin():
            self.assertEqual(before, db.get(Room, meeting["id"]).revision)


@unittest.skipUnless(PG_URL, "SCHEDULE_PG_URL not set")
class RoomLockPostgresTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if "127.0.0.1" not in PG_URL and "localhost" not in PG_URL:
            raise unittest.SkipTest("SCHEDULE_PG_URL must point at localhost")
        if "potato_server" in PG_URL or "mashpotato" in PG_URL:
            raise unittest.SkipTest("refusing a production database name")
        cls._prev_database_url = os.environ.get("DATABASE_URL")
        os.environ["DATABASE_URL"] = PG_URL
        os.environ["ADMIN_ENABLED"] = "0"
        from pathlib import Path

        from alembic import command
        from alembic.config import Config
        from sqlalchemy import create_engine, text

        root = Path(__file__).resolve().parents[1]
        eng = create_engine(PG_URL)
        with eng.begin() as connection:
            connection.execute(text("DROP SCHEMA public CASCADE"))
            connection.execute(text("CREATE SCHEMA public"))
        eng.dispose()
        cfg = Config(str(root / "alembic.v21.ini"))
        command.upgrade(cfg, "head")
        import database as database_module

        database_module._engine = create_engine(
            PG_URL, pool_size=60, max_overflow=20, pool_pre_ping=True
        )
        cls.database_module = database_module

    @classmethod
    def tearDownClass(cls):
        engine = getattr(cls, "database_module", None)
        if engine is not None:
            previous = engine._engine
            engine._engine = None
            if previous is not None:
                previous.dispose()
        if cls._prev_database_url is None:
            os.environ.pop("DATABASE_URL", None)
        else:
            os.environ["DATABASE_URL"] = cls._prev_database_url

    def _account(self, db, name: str):
        import secrets
        from datetime import timedelta as delta

        from db_v21.base import now as utc_now
        from db_v21.models.account import Account, AccountSession
        from user_auth import digest

        token = secrets.token_urlsafe(24)
        account = Account(
            login_email=f"{name}-{secrets.token_hex(3)}@example.test",
            password_hash="not-used-not-used",
            nickname=name[:30],
            account_type="USER",
            account_status="ACTIVE",
            approved=True,
        )
        db.add(account)
        db.flush()
        db.add(
            AccountSession(
                account_id=account.id,
                token_hash=digest(token),
                expires_at=utc_now() + delta(days=1),
            )
        )
        db.flush()
        return account

    def test_opposite_read_order_does_not_deadlock(self):
        from sqlalchemy import text

        from database import session
        from db_v21.models.room import Room
        from schedule.schemas import CreateMeetingIn
        from schedule.service import create_meeting, meeting_view, prepare_read_rooms
        from schedule.timeutil import seoul_today

        with session() as db, db.begin():
            owner = self._account(db, "owner")
            other = self._account(db, "other")
            today = seoul_today()
            room_a = create_meeting(
                db, owner, CreateMeetingIn(title="a", selected_dates=[today])
            )
            room_b = create_meeting(
                db, other, CreateMeetingIn(title="b", selected_dates=[today])
            )
            ids = (room_a["id"], room_b["id"])
            account_id = owner.id

        barrier = threading.Barrier(2)
        errors: list[BaseException] = []

        def read_pair(first: str, second: str) -> None:
            try:
                with session() as db, db.begin():
                    prepare_read_rooms(db, [first])
                    room = db.get(Room, first)
                    meeting_view(db, room, account_id, close_due=False)
                    barrier.wait(timeout=8)
                    db.execute(text("SELECT pg_sleep(0.3)"))
                    prepare_read_rooms(db, [second])
                    room2 = db.get(Room, second)
                    meeting_view(db, room2, account_id, close_due=False)
            except BaseException as exc:
                errors.append(exc)

        threads = [
            threading.Thread(target=read_pair, args=(ids[0], ids[1])),
            threading.Thread(target=read_pair, args=(ids[1], ids[0])),
        ]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join(timeout=15)
        self.assertFalse(any(thread.is_alive() for thread in threads))
        self.assertEqual([], [exc for exc in errors if _is_deadlock(exc)])

    def test_submit_statement_locks_the_room(self):
        from sqlalchemy import event

        from database import session
        from db_v21.models.room import RoomMember
        from schedule.deps import load_room
        from schedule.schemas import CreateMeetingIn
        from schedule.service import create_meeting, submit_response
        from schedule.timeutil import seoul_today

        with session() as db, db.begin():
            owner = self._account(db, "sql")
            created = create_meeting(
                db, owner, CreateMeetingIn(title="sql", selected_dates=[seoul_today()])
            )
            room_id = created["id"]
            collection_id = created["collectionId"]
            member_id = host_member_id(db, room_id, owner.id)

        statements: list[str] = []

        def on_sql(_conn, _cursor, statement, _params, _context, _executemany):
            statements.append(statement)

        event.listen(self.database_module.engine(), "before_cursor_execute", on_sql)
        try:
            with session() as db, db.begin():
                room = load_room(db, room_id)
                member = db.get(RoomMember, member_id)
                submit_response(db, room, member, collection_id, [], all_unavailable=True)
        finally:
            event.remove(self.database_module.engine(), "before_cursor_execute", on_sql)
        self.assertTrue(any("FOR UPDATE" in item.upper() for item in statements))

    def test_due_close_bumps_revision_once(self):
        from database import session
        from db_v21.base import now as utc_now
        from db_v21.models.room import Room
        from db_v21.models.schedule import ScheduleCollection
        from schedule.schemas import CreateMeetingIn
        from schedule.service import create_meeting, prepare_read_rooms
        from schedule.timeutil import seoul_now, seoul_today

        with session() as db, db.begin():
            owner = self._account(db, "due")
            created = create_meeting(
                db, owner, CreateMeetingIn(title="due", selected_dates=[seoul_today()])
            )
            room_id = created["id"]
            before = created["revision"]
            col = db.get(ScheduleCollection, created["collectionId"])
            col.closes_at = seoul_now(utc_now()) - timedelta(hours=1)

        errors: list[BaseException] = []

        def once() -> None:
            try:
                with session() as db, db.begin():
                    prepare_read_rooms(db, [room_id])
            except BaseException as exc:
                errors.append(exc)

        with ThreadPoolExecutor(max_workers=10) as pool:
            list(pool.map(lambda _: once(), range(10)))
        self.assertEqual([], [exc for exc in errors if _is_deadlock(exc)])
        self.assertEqual([], errors)
        with session() as db, db.begin():
            room = db.get(Room, room_id)
            self.assertEqual(before + 1, room.revision)

    def test_separate_close_is_visible_without_stale_cache(self):
        from datetime import datetime

        from database import session
        from db_v21.base import now as utc_now
        from db_v21.models.room import Room, RoomMember
        from db_v21.models.schedule import ScheduleCollection
        from schedule.schemas import CreateMeetingIn
        from schedule.service import collection_view, create_meeting, prepare_read_rooms
        from schedule.timeutil import seoul_now, seoul_today

        with session() as db, db.begin():
            owner = self._account(db, "cache")
            created = create_meeting(
                db, owner, CreateMeetingIn(title="cache", selected_dates=[seoul_today()])
            )
            room_id = created["id"]
            col = db.get(ScheduleCollection, created["collectionId"])
            col.closes_at = seoul_now(utc_now()) - timedelta(hours=1)
            stale_revision = created["revision"]

        with session() as db, db.begin():
            room = db.get(Room, room_id)
            member = db.scalar(
                select_member(db, room_id, owner.id)
            )
            loaded = db.get(ScheduleCollection, created["collectionId"])
            self.assertEqual("OPEN", loaded.status)
            stale_close = loaded.closes_at
            prepare_read_rooms(db, [room_id], voting=False)
            view = collection_view(db, room, member, close_due=False)
        self.assertGreater(view["revision"], stale_revision)
        seen = datetime.fromisoformat(view["closesAt"])
        self.assertTrue(seen > stale_close or view["status"] != "OPEN")

    def test_concurrent_submits_keep_every_member_and_revision(self):
        from database import session
        from db_v21.models.room import Room, RoomMember
        from db_v21.models.schedule import ScheduleResponse
        from schedule.schemas import CreateMeetingIn, JoinMeetingIn
        from schedule.service import create_meeting, join_meeting, submit_response
        from schedule.timeutil import seoul_today

        with session() as db, db.begin():
            host = self._account(db, "host")
            today = seoul_today()
            created = create_meeting(
                db, host, CreateMeetingIn(title="submit", selected_dates=[today])
            )
            room_id = created["id"]
            collection_id = created["collectionId"]
            before = created["revision"]
            people = [(host.id, host_member_id(db, room_id, host.id))]
            for index in range(7):
                account = self._account(db, f"m{index}")
                join_meeting(db, account, JoinMeetingIn(code=created["code"]))
                people.append((account.id, host_member_id(db, room_id, account.id)))
            joined_revision = db.get(Room, room_id).revision

        errors: list[BaseException] = []

        def send(person: tuple[str, str]) -> None:
            _account_id, member_id = person
            try:
                with session() as db, db.begin():
                    room = db.get(Room, room_id)
                    member = db.get(RoomMember, member_id)
                    from schedule.deps import load_room

                    room = load_room(db, room_id)
                    submit_response(
                        db, room, member, collection_id, [], all_unavailable=True
                    )
            except BaseException as exc:
                errors.append(exc)

        with ThreadPoolExecutor(max_workers=8) as pool:
            list(pool.map(send, people))
        self.assertEqual([], errors)
        with session() as db, db.begin():
            room = db.get(Room, room_id)
            stored = set(
                db.scalars(
                    select_responses(db, collection_id)
                )
            )
            self.assertEqual({member_id for _account_id, member_id in people}, stored)
            self.assertEqual(joined_revision + len(people), room.revision)

    def test_same_member_resubmit_keeps_one_complete_payload(self):
        from database import session
        from db_v21.models.room import RoomMember
        from db_v21.models.schedule import ScheduleCollection, ScheduleResponseRange
        from schedule.deps import load_room
        from schedule.schemas import CreateMeetingIn
        from schedule.service import create_meeting, submit_response
        from schedule.timeutil import seoul_today, to_seoul
        from sqlalchemy import select

        with session() as db, db.begin():
            owner = self._account(db, "resub")
            created = create_meeting(
                db, owner, CreateMeetingIn(title="resub", selected_dates=[seoul_today()])
            )
            room_id = created["id"]
            collection_id = created["collectionId"]
            member_id = host_member_id(db, room_id, owner.id)
            col = db.get(ScheduleCollection, collection_id)
            slot = to_seoul(col.scope_starts_at)
            one_range = [(slot, slot + timedelta(minutes=30))]

        errors: list[BaseException] = []

        def send(payload: tuple[list, bool]) -> None:
            ranges, all_unavailable = payload
            try:
                with session() as db, db.begin():
                    room = load_room(db, room_id)
                    member = db.get(RoomMember, member_id)
                    submit_response(
                        db,
                        room,
                        member,
                        collection_id,
                        ranges,
                        all_unavailable=all_unavailable,
                    )
            except BaseException as exc:
                errors.append(exc)

        with ThreadPoolExecutor(max_workers=2) as pool:
            list(pool.map(send, (([], True), (one_range, False))))
        self.assertEqual([], [exc for exc in errors if _is_deadlock(exc)])
        self.assertEqual([], errors, errors)
        with session() as db, db.begin():
            stored = list(
                db.scalars(
                    select(ScheduleResponseRange).where(
                        ScheduleResponseRange.collection_id == collection_id,
                        ScheduleResponseRange.room_member_id == member_id,
                    )
                )
            )
        if not stored:
            return
        self.assertEqual(1, len(stored))
        self.assertEqual(slot, to_seoul(stored[0].starts_at))
        self.assertEqual(slot + timedelta(minutes=30), to_seoul(stored[0].ends_at))

    def test_read_write_mix_at_10_30_50(self):
        import time

        from database import session
        from db_v21.models.room import Room, RoomMember
        from schedule.deps import load_room
        from schedule.schemas import CreateMeetingIn, JoinMeetingIn
        from schedule.service import (
            create_meeting,
            join_meeting,
            meeting_view,
            prepare_read_rooms,
            submit_response,
        )
        from schedule.timeutil import seoul_today

        with session() as db, db.begin():
            host = self._account(db, "load")
            today = seoul_today()
            shared = create_meeting(
                db, host, CreateMeetingIn(title="shared", selected_dates=[today])
            )
            shared_id = shared["id"]
            collection_id = shared["collectionId"]
            people = []
            for index in range(50):
                account = self._account(db, f"u{index:02d}")
                create_meeting(
                    db, account, CreateMeetingIn(title=f"own-{index}", selected_dates=[today])
                )
                join_meeting(db, account, JoinMeetingIn(code=shared["code"]))
                people.append((account.id, host_member_id(db, shared_id, account.id)))

        def worker(person: tuple[str, str]) -> tuple[float, str | None]:
            account_id, member_id = person
            started = time.perf_counter()
            try:
                with session() as db, db.begin():
                    rooms = list(
                        db.scalars(
                            __import__("sqlalchemy", fromlist=["select"]).select(Room)
                            .join(RoomMember, RoomMember.room_id == Room.id)
                            .where(
                                RoomMember.account_id == account_id,
                                RoomMember.membership_status == "ACTIVE",
                            )
                            .order_by(Room.created_at.desc())
                        ).unique()
                    )
                    prepare_read_rooms(db, [room.id for room in rooms])
                    for room in rooms:
                        meeting_view(db, room, account_id, close_due=False)
                with session() as db, db.begin():
                    prepare_read_rooms(db, [shared_id])
                    room = db.get(Room, shared_id)
                    meeting_view(db, room, account_id, close_due=False)
                with session() as db, db.begin():
                    room = load_room(db, shared_id)
                    member = db.get(RoomMember, member_id)
                    submit_response(
                        db, room, member, collection_id, [], all_unavailable=True
                    )
            except BaseException as exc:
                state = _sqlstate(exc) or ("40P01" if _is_deadlock(exc) else type(exc).__name__)
                return time.perf_counter() - started, state
            return time.perf_counter() - started, None

        for count in (10, 30, 50):
            for _round in range(3):
                with ThreadPoolExecutor(max_workers=count) as pool:
                    results = list(pool.map(worker, people[:count]))
                ok = [item[0] for item in results if item[1] is None]
                bad = [item[1] for item in results if item[1] is not None]
                deadlocks = sum(1 for item in bad if item == "40P01")
                mean = statistics.fmean(ok) if ok else float("nan")
                worst = max(ok) if ok else float("nan")
                print(
                    f"AFTER n={count} ok={len(ok)} fail={len(bad)} deadlocks={deadlocks} mean_s={mean:.3f} max_s={worst:.3f}"
                )
                self.assertEqual(0, deadlocks)
                self.assertEqual([], bad)
                self.assertEqual(count, len(ok))


def select_member(db, room_id: str, account_id: str):
    from sqlalchemy import select

    from db_v21.models.room import RoomMember

    return select(RoomMember).where(
        RoomMember.room_id == room_id, RoomMember.account_id == account_id
    )


def host_member_id(db, room_id: str, account_id: str) -> str:
    return db.scalar(select_member(db, room_id, account_id)).id


def select_responses(db, collection_id: str):
    from sqlalchemy import select

    from db_v21.models.schedule import ScheduleResponse

    return select(ScheduleResponse.room_member_id).where(
        ScheduleResponse.collection_id == collection_id
    )
