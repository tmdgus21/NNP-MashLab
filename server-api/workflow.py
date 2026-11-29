"""Q13 legacy meeting read and owner delete. Role assignment and CP-SAT are not in this module."""
import hashlib
import secrets
import hmac
import json
import os
from copy import deepcopy

from fastapi import HTTPException
from sqlalchemy import select

from database import ConsentRow, Member, Proposal, Room, RoomEvent, Submission, now, uid
from models import ensure_guest_account, resolve_user_account, room_time_bounds, sync_room_roles
from admin import lifecycle
from admin.security import enabled as admin_enabled
from workflow_models import Conditions, JoinMeeting, Revision

def fail(status, message):
    raise HTTPException(status, detail=message)


def token_hash(token):
    return hashlib.sha256(token.encode()).hexdigest()


def creation_identity(db, key, scope, request):
    if not key:
        return secrets.token_urlsafe(32), None, None, None
    if len(key) < 32 or len(key) > 128:
        fail(422, "Idempotency-Key는 32~128자여야 합니다.")
    secret = os.getenv("APP_SESSION_SECRET")
    if not secret and os.getenv("DATABASE_URL", "").startswith("sqlite"):
        secret = "isolated-test-secret-not-for-production"
    if not secret:
        fail(503, "세션 설정이 준비되지 않았습니다.")
    key_hash = token_hash(scope + ":" + key)
    fingerprint = token_hash(json.dumps(request.model_dump(), sort_keys=True, ensure_ascii=False))
    token = hmac.new(secret.encode(), key_hash.encode(), hashlib.sha256).hexdigest()
    existing = db.scalar(select(Member).where(Member.request_key_hash == key_hash))
    if existing and existing.request_hash != fingerprint:
        fail(409, "동일한 요청 키에 다른 입력을 사용할 수 없습니다.")
    if existing:
        room = db.scalar(select(Room).where(Room.id == existing.room_id).with_for_update())
        if room.status == "deleted":
            fail(410, "방장이 삭제한 모임입니다.")
        lifecycle.check(db, room)
        return token, key_hash, fingerprint, {"meeting": meeting_view(db, room), "actorId": existing.id, "token": token}
    return token, key_hash, fingerprint, None


def identity(db, authorization):
    if not authorization or not authorization.startswith("Bearer "):
        fail(401, "참가자 인증이 필요합니다.")
    member = db.scalar(select(Member).where(Member.token_hash == token_hash(authorization[7:])))
    if not member:
        fail(401, "유효하지 않은 참가자 인증입니다.")
    return member


def access(db, room_id, authorization, expected=None, host=False, mutable=False, allow_deleted=False):
    member = identity(db, authorization)
    if member.room_id != room_id:
        fail(403, "다른 모임에는 접근할 수 없습니다.")
    room = db.scalar(select(Room).where(Room.id == room_id).with_for_update())
    if not room:
        fail(404, "모임을 찾을 수 없습니다.")
    if host and room.host_id != member.id:
        fail(403, "방장만 할 수 있는 작업입니다.")
    if room.status == "deleted":
        if allow_deleted:
            return room, member
        fail(410, "방장이 삭제한 모임입니다.")
    lifecycle.check(db, room, write=mutable or expected is not None)
    if mutable and room.status == "finalized":
        fail(409, "이미 최종 확정된 모임입니다.")
    if expected is not None and expected != room.revision:
        fail(409, "다른 변경이 있습니다. 새로고침 후 다시 시도해 주세요.")
    return room, member


def members(db, room):
    return list(
        db.scalars(
            select(Member)
            .where(Member.room_id == room.id, Member.membership_status == "ACTIVE")
            .order_by(Member.created_at, Member.id)
        )
    )


def latest_submission(db, member_id, current=True):
    query = select(Submission).where(Submission.member_id == member_id)
    if current and admin_enabled():
        member = db.get(Member, member_id)
        room = db.get(Room, member.room_id) if member else None
        if room:
            life = lifecycle.ensure(db, room)
            if life.starts_at:
                query = query.where(Submission.created_at >= life.starts_at)
    return db.scalar(query.order_by(Submission.version.desc()).limit(1))


def latest_proposal(db, room):
    query = select(Proposal).where(Proposal.room_id == room.id)
    if admin_enabled():
        life = lifecycle.ensure(db, room)
        query = query.where(Proposal.round > life.base_round)
    return db.scalar(query.order_by(Proposal.round.desc()).limit(1))


def event(db, room, message, event_type="INFO", actor_member_id=None):
    db.add(
        RoomEvent(
            room_id=room.id,
            message=message,
            event_type=event_type,
            actor_member_id=actor_member_id,
        )
    )


def empty_plan(round_number):
    return {"round": round_number, "status": "idle", "assignments": [], "notices": []}


def meeting_view(db, room):
    db.flush()
    proposal = latest_proposal(db, room)
    rows = members(db, room)
    participants = []
    for p in rows:
        submission = latest_submission(db, p.id)
        consent = db.scalar(select(ConsentRow).where(ConsentRow.proposal_id == proposal.id, ConsentRow.member_id == p.id)) if proposal and not room.dirty else None
        participants.append({"id": p.id, "name": p.nickname, "conditions": submission.confirmed if submission else Conditions().model_dump(), "submitted": submission is not None, "conditionVersion": submission.version if submission else 0, "consent": consent.status if consent else "pending", "consentRound": proposal.round if consent else 0, "reviewNote": consent.note if consent else ""})
    prior = None
    if proposal:
        previous = proposal if room.dirty else db.scalar(select(Proposal).where(Proposal.room_id == room.id, Proposal.round < proposal.round).order_by(Proposal.round.desc()).limit(1))
        prior = deepcopy(previous.plan) if previous else None
    settings = {k: v for k, v in (room.config or {}).items() if k not in ("name", "_lifecycle")}
    return {"id": room.id, "code": room.code, "hostId": room.host_id, "timezone": "Asia/Seoul", **settings, "revision": room.revision, "round": room.round, "status": room.status, "participants": participants, "plan": deepcopy(proposal.plan) if proposal and not room.dirty else empty_plan(room.round), "previousPlan": prior, "history": list(db.scalars(select(RoomEvent.message).where(RoomEvent.room_id == room.id).order_by(RoomEvent.created_at, RoomEvent.id)))[-100:]}


def new_meeting(db, request, request_key=None, account_authorization=None):
    token, key_hash, fingerprint, replay = creation_identity(db, request_key, "create", request)
    if replay:
        return replay
    member_id, room_id = uid(), uid()
    alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    for _ in range(10):
        code = "".join(secrets.choice(alphabet) for _ in range(8))
        if not db.scalar(select(Room.id).where(Room.code == code)):
            break
    settings = request.model_dump()
    starts_at, ends_at = room_time_bounds(settings)
    host_account = resolve_user_account(db, account_authorization) or ensure_guest_account(db, request.name)
    room = Room(
        id=room_id,
        code=code,
        created_by_account_id=host_account.id,
        host_id=member_id,
        title=settings.get("title") or request.name,
        starts_at=starts_at,
        ends_at=ends_at,
        lifecycle_status="COLLECTING_CONDITIONS",
        config=settings,
        revision=1,
        round=0,
        status="collecting",
        dirty=True,
    )
    db.add(room)
    db.flush()
    db.add(
        Member(
            id=member_id,
            room_id=room_id,
            account_id=host_account.id,
            nickname=request.name,
            room_role="OWNER",
            membership_status="ACTIVE",
            token_hash=token_hash(token),
            request_key_hash=key_hash,
            request_hash=fingerprint,
        )
    )
    # room_events.actor_member_id FK requires room_members row first (PostgreSQL)
    db.flush()
    sync_room_roles(db, room, settings.get("roles") or [], settings.get("roleNeeds"))
    if admin_enabled():
        lifecycle.ensure(db, room)
    event(db, room, "모임이 생성됐습니다.", event_type="ROOM_CREATED", actor_member_id=member_id)
    return {"meeting": meeting_view(db, room), "actorId": member_id, "token": token}


def join_meeting(request: JoinMeeting, db, idempotency_key: str | None = None, account_authorization: str | None = None):
    token, key_hash, fingerprint, replay = creation_identity(db, idempotency_key, "join", request)
    if replay:
        return replay
    room = db.scalar(select(Room).where(Room.code == request.code.upper()).with_for_update())
    if not room or room.status == "deleted":
        fail(404, "초대 코드를 확인해 주세요.")
    if key_hash:
        _, _, _, replay = creation_identity(db, idempotency_key, "join", request)
        if replay:
            return replay
    lifecycle.check(db, room, write=True)
    if room.status == "finalized":
        fail(409, "확정된 모임에는 참가할 수 없습니다.")
    existing = members(db, room)
    if len(existing) >= 20:
        fail(409, "현재 모임은 최대 20명까지 참여할 수 있습니다.")
    if any(p.nickname.casefold() == request.name.casefold() for p in existing):
        fail(409, "이미 사용 중인 닉네임입니다. 기존 참여자는 저장된 인증으로 접속해 주세요.")
    member_id = uid()
    account = resolve_user_account(db, account_authorization) or ensure_guest_account(db, request.name)
    if account.account_type == "USER":
        already = db.scalar(
            select(Member.id).where(
                Member.room_id == room.id,
                Member.account_id == account.id,
                Member.membership_status == "ACTIVE",
            )
        )
        if already:
            fail(409, "이미 이 계정으로 참가한 모임입니다.")
    db.add(
        Member(
            id=member_id,
            room_id=room.id,
            account_id=account.id,
            nickname=request.name,
            room_role="MEMBER",
            membership_status="ACTIVE",
            token_hash=token_hash(token),
            request_key_hash=key_hash,
            request_hash=fingerprint,
        )
    )
    # room_events.actor_member_id FK requires room_members row first (PostgreSQL)
    db.flush()
    room.dirty, room.status = True, "collecting"
    room.lifecycle_status = "COLLECTING_CONDITIONS"
    room.revision += 1
    event(db, room, f"{request.name}님이 참가했습니다.", event_type="MEMBER_JOINED", actor_member_id=member_id)
    return {"meeting": meeting_view(db, room), "actorId": member_id, "token": token}


def get_meeting(room_id: str, authorization: str | None, db):
    room, _ = access(db, room_id, authorization)
    return meeting_view(db, room)


def delete_meeting(room_id: str, request: Revision, authorization: str | None, db):
    # Logical deletion preserves audit/history, but all public access is revoked.
    # The host can safely retry after a lost response, even with the old revision.
    room, _ = access(db, room_id, authorization, request.expectedRevision, host=True, allow_deleted=True)
    if room.status != "deleted":
        room.status = "deleted"
        room.lifecycle_status = "CANCELLED"
        room.deleted_at = now()
        room.revision += 1
        event(db, room, "방장이 모임을 삭제했습니다.", event_type="ROOM_DELETED")
    return {"deleted": True}

