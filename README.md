# Potato Meet

앱은 `apps/android`의 Kotlin Potato Meet입니다. 일정은 가능 시간을 세어 후보를 만들고, 후보가 둘 이상이면 투표하고 하나면 확정합니다. Qwen은 후보 설명만 씁니다.

React Native 앱은 저장소에 없습니다. 기존 모임 행은 그대로 두고, 그 모임의 방장만 조회 후 삭제할 수 있습니다. DB 테이블과 Alembic 파일은 지우지 않았습니다.

## 앱

```powershell
cd apps/android
.\gradlew.bat ktlintCheck testDebugUnitTest assembleDebug
```

서명 릴리스는 `.github/workflows/potato-meet-release.yml`입니다.

## 서버 테스트

```powershell
cd server-api
$env:DATABASE_URL='sqlite://'
$env:ADMIN_ENABLED='0'
python -m unittest discover -s tests -v
```

## 서버 운영

기존 서버의 기본 docker-compose.yml, Caddyfile과 모니터링을 보존합니다. docker-compose.ai.yml만 추가하여 FastAPI에 DB 환경파일과 Qwen Unix socket 및 APK 읽기 전용 마운트를 제공합니다. `.env.database`는 0600이며 DB_USER/DB_PASSWORD/DB_NAME/APP_SESSION_SECRET를 포함합니다. APP_SESSION_SECRET는 재시도 세션 복구에 사용하므로 안정적으로 유지합니다.

```sh
cd /home/linuxuser/projects/NNP-MashLab
bash infra/deploy.sh
python3 infra/backup_database.py --verify-restore
# 실제 테스트 모임을 생성하는 명시적 통합 테스트
docker exec backend-api python tests/live_service.py
```

배포는 백업→이미지 빌드→21개 이상 단위 테스트→추가형 마이그레이션→FastAPI만 교체→상태 확인 순서입니다. 실패 시 이전 이미지로 복구하며 DB schema를 파괴적으로 되돌리지 않습니다. Caddy/DB/Qwen은 재생성하지 않습니다.

Qwen3-1.7B Q8_0은 기존 systemd 서비스를 유지합니다. 127.0.0.1:8080만 수신합니다. socket/proxy는 Docker의 별도 loopback에서 호스트 모델에 접근하도록 하는 로컬 Unix socket 다리이며 Caddy에 모델 포트를 공개하지 않습니다. Qwen은 확정 후보 설명만 만들고, 일정 후보는 서버의 슬롯 집계가 만듭니다.

매일 systemd timer로 PostgreSQL custom-format dump와 세션 비밀 환경파일을 0600으로 `/home/linuxuser/conditional-ok-backups/postgres`에 저장하고 14일 보관합니다. 복원 검증은 임시 DB를 만들어 실제 restore 후 그 DB만 삭제합니다. 현재 백업은 같은 서버에 있으므로 별도 서버/스토리지의 암호화된 off-site 백업은 추가 운영 작업입니다.

검증 기록: `server-api/reports/production-live.json`. 실제 테스트 결과와 APK 설치 검증은 최종 보고를 기준으로 하며 과거 Mock/Debug 검증과 구분합니다.
