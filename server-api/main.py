import asyncio
from contextlib import asynccontextmanager
import logging
from pathlib import Path

from fastapi import FastAPI
from fastapi.responses import FileResponse, JSONResponse
from prometheus_fastapi_instrumentator import Instrumentator
from sqlalchemy.exc import IntegrityError, OperationalError
from database import initialize
from public_routes import router as public_router
from review_otp import router as review_otp_router
from user_auth import purge_expired_auth_records, router as user_auth_router
from admin.auth import router as admin_auth_router
from admin.routes import router as admin_router
from admin.security import enabled as admin_enabled, purge_expired_statutory_audit_logs
from admin.lifecycle import sweep as admin_sweep
from schedule import router as schedule_router
from schedule import service as schedule_service
from schedule.events import bind_loop



@asynccontextmanager
async def lifespan(app):
    for attempt in range(30):
        try:
            initialize()
            break
        except OperationalError:
            if attempt == 29:
                raise
            await asyncio.sleep(2)
    bind_loop(asyncio.get_running_loop())
    tasks = []

    async def schedule_sweep_worker():
        while True:
            await asyncio.sleep(60)
            try:
                await asyncio.to_thread(schedule_service.sweep)
            except Exception:
                logging.getLogger(__name__).error(
                    "Schedule sweep failed; retrying next interval", exc_info=True
                )
            try:
                await asyncio.to_thread(purge_expired_auth_records)
            except Exception:
                logging.getLogger(__name__).error(
                    "Auth record purge failed; retrying next interval", exc_info=True
                )
            try:
                await asyncio.to_thread(purge_expired_statutory_audit_logs)
            except Exception:
                logging.getLogger(__name__).error(
                    "Statutory audit purge failed; retrying next interval", exc_info=True
                )

    # Potato Meet grace / 24h input / voting deadlines — always on
    try:
        await asyncio.to_thread(schedule_service.sweep)
    except Exception:
        logging.getLogger(__name__).warning(
            "Initial schedule sweep skipped", exc_info=True
        )
    try:
        await asyncio.to_thread(purge_expired_auth_records)
    except Exception:
        logging.getLogger(__name__).warning(
            "Initial auth record purge skipped", exc_info=True
        )
    try:
        await asyncio.to_thread(purge_expired_statutory_audit_logs)
    except Exception:
        logging.getLogger(__name__).warning(
            "Initial statutory audit purge skipped", exc_info=True
        )
    tasks.append(asyncio.create_task(schedule_sweep_worker()))

    if admin_enabled():
        # Explicit migration must already be applied; never create admin tables here.
        await asyncio.to_thread(admin_sweep)

        async def admin_expiry_worker():
            while True:
                await asyncio.sleep(60)
                try:
                    await asyncio.to_thread(admin_sweep)
                except Exception:
                    logging.getLogger(__name__).error(
                        "Lifecycle sweep failed; retrying next interval"
                    )

        tasks.append(asyncio.create_task(admin_expiry_worker()))
    try:
        yield
    finally:
        bind_loop(None)
        for task in tasks:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass


app = FastAPI(lifespan=lifespan)
Instrumentator().instrument(app).expose(app, endpoint="/metrics")
# Potato Meet schedule. Legacy rooms are read and owner-deleted inside this router.
app.include_router(schedule_router)
app.include_router(user_auth_router)
app.include_router(public_router)
app.include_router(review_otp_router)
app.include_router(admin_auth_router)
app.include_router(admin_router)

@app.middleware('http')
async def admin_lifecycle_checks(request, call_next):
    if admin_enabled() and (request.url.path.startswith(('/v1/', '/admin-api/', '/rooms'))):
        try: await asyncio.to_thread(admin_sweep)
        except Exception:
            return JSONResponse(status_code=503, content={'detail':'관리 데이터 준비 상태를 확인해 주세요.'})
    response = await call_next(request)
    if request.url.path.startswith('/admin-api/'):
        response.headers['Cache-Control'] = 'no-store'
        response.headers['X-Content-Type-Options'] = 'nosniff'
    return response



@app.exception_handler(IntegrityError)
async def conflict_error(request, exc):
    return JSONResponse(status_code=409, content={"detail": "중복된 입력 또는 동시 변경입니다. 새로고침 후 다시 시도해 주세요."})


@app.exception_handler(OperationalError)
async def database_error(request, exc):
    orig = getattr(exc, "orig", None)
    sqlstate = getattr(orig, "sqlstate", None) or getattr(orig, "pgcode", None)
    logging.getLogger(__name__).warning(
        "database operational error path=%s sqlstate=%s",
        request.url.path,
        sqlstate or "unknown",
    )
    return JSONResponse(status_code=503, content={"detail": "저장소 연결에 실패했습니다. 잠시 후 재시도하세요."})


LANDING_PAGE = Path(__file__).resolve().parent / "landing" / "index.html"


@app.api_route("/", methods=["GET", "HEAD"])
def read_root():
    # 웹 소개 페이지. 파일이 없으면 기존 JSON 응답으로 동작한다.
    if LANDING_PAGE.is_file():
        return FileResponse(LANDING_PAGE, media_type="text/html; charset=utf-8")
    return {
        "status": "success",
        "message": "FastAPI가 실행 중입니다."
    }

