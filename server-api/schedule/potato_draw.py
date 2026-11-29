"""Shared latest draw for a confirmed meeting."""
from secrets import SystemRandom
from typing import Annotated
from uuid import uuid4

from fastapi import APIRouter, Depends
from pydantic import Field, StringConstraints
from sqlalchemy import event, select

from db_v21.models.room import RoomMember
from db_v21.models.schedule import ScheduleResult
from schedule.deps import db_session, fail, load_room, require_account, require_member
from schedule.events import publish_now
from schedule.schemas import ApiModel

router = APIRouter()
Label = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=80)]


class PotatoDrawIn(ApiModel):
    member_ids: list[Annotated[str, Field(min_length=1, max_length=36)]] = Field(min_length=1)
    labels: list[Label] = Field(min_length=1)
    expected_draw_id: str | None = Field(default=None, max_length=36)


def confirmed_room(db, room_id, account_id, *, lock):
    room = load_room(db, room_id, for_update=lock)
    require_member(db, room, account_id)
    if room.progress_status != "finalized" or db.get(ScheduleResult, room.id) is None:
        fail(409, "일정이 확정된 모임에서 감자를 뽑을 수 있어요.")
    return room


@router.get("/meetings/{room_id}/potato-draw")
def get_draw(room_id: str, account=Depends(require_account), db=Depends(db_session)):
    room = confirmed_room(db, room_id, account.id, lock=False)
    return {"draw": (room.meeting_settings or {}).get("potatoDraw")}


@router.post("/meetings/{room_id}/potato-draw")
def create_draw(room_id: str, body: PotatoDrawIn, account=Depends(require_account), db=Depends(db_session)):
    room = confirmed_room(db, room_id, account.id, lock=True)
    settings = room.meeting_settings or {}
    previous = settings.get("potatoDraw")
    if body.expected_draw_id != (previous["id"] if previous else None):
        fail(409, "다른 참가자가 먼저 감자를 뽑았어요. 최신 결과를 확인해 주세요.")

    members = set(body.member_ids)
    if len(members) != len(body.member_ids) or len(body.labels) > len(members):
        fail(422, "참가자와 감자 수를 확인해 주세요.")
    active = set(db.scalars(select(RoomMember.id).where(
        RoomMember.room_id == room.id, RoomMember.membership_status == "ACTIVE"
    )))
    if not members.issubset(active):
        fail(422, "현재 모임 참가자만 선택할 수 있어요.")

    labels = body.labels + ["꽝"] * (len(members) - len(body.labels))
    SystemRandom().shuffle(labels)
    draw = {
        "id": str(uuid4()),
        "assignments": [
            {"memberId": member, "label": label}
            for member, label in zip(body.member_ids, labels, strict=True)
        ],
    }
    room.meeting_settings = {**settings, "potatoDraw": draw}
    room.revision += 1
    revision = room.revision
    event.listen(db, "after_commit", lambda _: publish_now(room_id, "potato_drawn", revision), once=True)
    return {"draw": draw}
