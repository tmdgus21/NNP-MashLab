# Potato Meet | 포테이토 미트

**복잡한 일정 조율을 간단하게, 우리 그때 보자!**

포테이토 미트는 여러 사람의 일정을 수집하고 모임 시간을 추천하여 투표와 일정 확정까지 연결하는 Android 기반 일정 조율 서비스입니다.

- 개발팀: N&P 매쉬포테이토
- 서비스 소개 및 APK: [oranganman.site](https://oranganman.site)
- 저장소: [NNP-MashLab](https://github.com/tmdgus21/NNP-MashLab)

## 1. 개발 배경 및 목적

여러 사람이 약속을 잡을 때 각자의 일정을 확인하고 공통 시간을 찾기 위해 반복적인 대화가 필요합니다. 포테이토 미트는 이러한 과정에서 발생하는 시간과 노력을 줄이기 위해 개발되었습니다.

소규모 모임을 대상으로 최소한의 일정 입력부터 최종 약속 확정까지 하나의 흐름으로 제공하며, 시스템 설계부터 개발, 테스트, 서버 배포 및 운영까지 직접 구현하는 것을 목표로 합니다.

## 2. 주요 기능

| 기능 | 설명 |
| --- | --- |
| 이메일 인증 | 이메일 OTP를 이용한 계정 인증 |
| 모임 생성 및 초대 | 모임 조건 설정 및 초대 링크를 통한 참여 |
| 일정 입력 | 30분 단위로 개인 일정 입력 |
| 후보 시간 산출 | 참여자 일정에 기반한 모임 후보 시간 계산 |
| AI 후보 분석 | 후보별 장점, 고려 사항 및 추천 근거 제공 |
| 투표 및 자동 확정 | 복수 후보 투표 및 단일 후보 자동 확정 |
| 재조율 | 적합한 후보가 없는 경우 일정 재조율 |

## 3. 서비스 이용 흐름

```mermaid
flowchart TD
    A[모임 생성] --> B[초대 링크 공유 및 참여]
    B --> C[개인 일정 입력]
    C --> D[서버 후보 시간 계산]
    D --> E{후보 개수}
    E -->|0개| F[재조율]
    F --> C
    E -->|1개| G[자동 확정]
    E -->|2개 이상| H[후보 비교 및 투표]
    H --> G
```

AI는 후보 비교와 추천 근거 설명을 지원하며, 후보 산출과 최종 확정은 서버의 조율 규칙에 따라 처리합니다.

## 4. 프로젝트 차별성

| 설계 방향 | 기대 효과 |
| --- | --- |
| 최소한의 일정 입력 | 별도의 개인 캘린더 관리 부담 감소 |
| 조율 과정 자동화 | 후보 산출부터 투표·확정까지 반복적인 대화 감소 |
| 규칙 기반 계산과 AI 분석 분리 | 일정 계산의 일관성을 유지하면서 선택에 필요한 설명 제공 |

## 5. 기술 스택

| 영역 | 기술 |
| --- | --- |
| Mobile | Kotlin, Android |
| Backend | Python, FastAPI |
| Database | PostgreSQL, Alembic |
| AI | Qwen3-1.7B |
| Infrastructure | Ubuntu, Vultr, Docker Compose, Caddy |
| CI/CD | GitHub Actions |
| Monitoring | Prometheus, Grafana, Node Exporter, cAdvisor, PostgreSQL Exporter |
| Security | HTTPS, 이메일 OTP, 세션 토큰 |

## 6. 시스템 아키텍처

```mermaid
flowchart LR
    A[Android App] -->|HTTPS| B[Caddy]
    W[Web Browser] -->|HTTPS| B
    B --> C[FastAPI]
    C --> D[(PostgreSQL)]
    C -->|후보 설명 요청| E[Qwen]
    C -->|SMTP| F[Email Service]
    C -. Metrics .-> G[Prometheus]
    D -. Exporter .-> G
    G --> H[Grafana]
    I[GitHub Actions] -. 테스트 및 배포 .-> C
```

FastAPI는 인증, 모임 관리, 일정 계산 및 투표를 처리합니다. PostgreSQL은 서비스 데이터를 관리하며 Qwen은 후보 설명을 생성합니다. AI 모델은 외부에 직접 공개하지 않습니다.

## 7. 저장소 구조

```text
NNP-MashLab/
├── apps/android/       # Android 앱
├── server-api/         # 백엔드 API 및 테스트
├── infra/              # 인프라 및 운영 스크립트
├── .github/workflows/  # CI/CD 및 릴리스
└── README.md
```

주요 디렉터리만 표시한 구조입니다.

## 8. 개발 및 운영

- GitHub Actions를 이용한 자동 테스트 및 서버 배포
- Docker Compose 기반 서비스 운영과 Caddy HTTPS 리버스 프록시
- Alembic을 이용한 데이터베이스 스키마 변경 관리
- Prometheus와 Grafana를 이용한 서버 및 서비스 모니터링
- PostgreSQL 정기 백업 및 복원 검증
- 단위 테스트와 실제 서비스 통합 테스트를 구분하여 검증

### Android 빌드 및 테스트 (Windows)

```powershell
cd apps/android
.\gradlew.bat ktlintCheck testDebugUnitTest assembleDebug
```

서명 릴리스 워크플로우: [potato-meet-release.yml](.github/workflows/potato-meet-release.yml)

### 백엔드 테스트 (Windows)

```powershell
cd server-api
$env:DATABASE_URL='sqlite://'
$env:ADMIN_ENABLED='0'
python -m unittest discover -s tests -v
```

### 운영 배포 및 복원 검증

운영 권한 및 환경 설정을 갖춘 서버에서 실행합니다.

```bash
cd /home/linuxuser/projects/NNP-MashLab
bash infra/deploy.sh
python3 infra/backup_database.py --verify-restore
```

실제 운영 통합 테스트는 테스트 모임을 생성하므로 명시적으로 실행합니다.

```bash
docker exec backend-api python tests/live_service.py
```

배포는 백업, 이미지 빌드, 테스트, 마이그레이션, API 교체 및 상태 확인 순으로 진행됩니다. 실패 시 이전 이미지로 복구하며 DB 스키마를 파괴적으로 되돌리지 않습니다. Caddy, DB, Qwen은 재생성하지 않습니다.

기존 서버의 기본 `docker-compose.yml`, Caddyfile과 모니터링을 보존합니다. `docker-compose.ai.yml`만 추가하여 FastAPI에 DB 환경파일과 Qwen Unix socket 및 APK 읽기 전용 마운트를 제공합니다. `.env.database`는 0600이며 `DB_USER`/`DB_PASSWORD`/`DB_NAME`/`APP_SESSION_SECRET`를 포함합니다. `APP_SESSION_SECRET`는 재시도 세션 복구에 사용하므로 안정적으로 유지합니다.

Qwen3-1.7B Q8_0은 기존 systemd 서비스를 유지합니다. `127.0.0.1:8080`만 수신합니다. socket/proxy는 Docker의 별도 loopback에서 호스트 모델에 접근하도록 하는 로컬 Unix socket 다리이며 Caddy에 모델 포트를 공개하지 않습니다. Qwen은 확정 후보 설명만 만들고, 일정 후보는 서버의 슬롯 집계가 만듭니다.

매일 systemd timer로 PostgreSQL custom-format dump와 세션 비밀 환경파일을 0600으로 `/home/linuxuser/conditional-ok-backups/postgres`에 저장하고 14일 보관합니다. 복원 검증은 임시 DB를 만들어 실제 restore 후 그 DB만 삭제합니다. 현재 백업은 같은 서버에 있으므로 별도 서버/스토리지의 암호화된 off-site 백업은 추가 운영 작업입니다.

검증 기록: `server-api/reports/production-live.json`. 실제 테스트 결과와 APK 설치 검증은 최종 보고를 기준으로 하며 과거 Mock/Debug 검증과 구분합니다.

## 9. 프로젝트 성과 및 향후 개선

- Android 앱과 백엔드 API를 연동한 일정 조율 기능 구현
- 후보 산출 및 투표·자동 확정 흐름 구현
- AI 기반 후보 설명 기능 구현
- 공개 웹페이지, APK 제공 및 서버 배포 환경 구축
- 자동 테스트, 배포, 모니터링 및 백업 체계 구축

향후에는 실제 사용자 피드백을 기반으로 사용성을 개선하고, 알림 및 개인 일정 연동 기능의 필요성을 검토할 수 있습니다.

현재 프로젝트는 교육 목적의 개발 결과물이며, 앱 마켓 정식 출시 여부 및 실제 사용자 성과는 별도로 검증해야 합니다.

## 10. 개발팀

**N&P 매쉬포테이토**

모바일 앱, 백엔드, 데이터베이스, AI 및 인프라를 연계하여 일정 조율 서비스를 개발한 팀 프로젝트입니다.
