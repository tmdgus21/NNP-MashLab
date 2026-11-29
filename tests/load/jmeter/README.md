# Potato Meet JMeter 부하 테스트

로컬 Windows, Java 21, Apache JMeter 기준이다. 이 디렉터리는 테스트 계획과 실행 스크립트만 둔다. 서버, API, DB, 조율 정책은 바꾸지 않는다.

운영 서버(`oranganman.site`) 대상 실행과 이 파일들의 커밋은 별도 승인 전이다.

## 구성

| 파일 | 역할 |
|---|---|
| `smoke.jmx` | `GET /v1/time`, `GET /v1/auth/me`, `GET /v1/meetings` 1회. 로그인 호출 없음 |
| `api-load.jmx` | 모임 생성·참여·조회·시간 제출. 상태가 `VOTING`일 때만 빈 투표 |
| `ai-load.jmx` | 모임 1·3·5개. 유예, 조율, AI 요약을 샘플로 나눔 |
| `prepare-tokens.ps1` | 토큰이 비어 있는 계정만 OTP 1회. `/login/resend`는 호출하지 않음 |
| `run.ps1` | 계획 실행과 HTML 보고서 |
| `data/users.example.csv` | 형식 예시. 비밀번호·토큰 없음 |
| `data/users.csv` | 로컬 계정. gitignore |
| `results/` | jtl과 HTML. gitignore |

## 계정 준비

부하 테스트 계정은 서버 안에서만 만든다. 가입 API와 메일은 쓰지 않는다. `--count`는 10, 30, 50만 받는다. 계정 주소는 `jmeter-01@local.invalid`부터 `jmeter-50@local.invalid`까지다. 이 도메인은 가입 API가 거절한다.

다시 실행하면 같은 번호의 계정을 새로 만들지 않고, 기존 테스트 세션을 끊은 뒤 12시간짜리 세션을 다시 발급한다. 그 이메일이 기록된 테스트 계정 ID와 다르면 비밀번호와 세션을 바꾸지 않고 멈춘다.

`data/users.csv`와 `data/account-ids.json`은 gitignore다. CSV는 `email,password,token`이고 `run.ps1`이 그대로 읽는다. 비밀번호와 토큰은 화면과 로그에 나오지 않는다. 파일은 현재 사용자만 읽을 수 있게 권한을 줄인다.

CLI는 API 컨테이너 안에서 실행하지 않는다. 이미지 레이어에 쓰면 컨테이너를 다시 만들 때 계정 ID 파일이 사라진다. 운영에서는 호스트의 `/home/linuxuser/conditional-ok-backups/jmeter/`를 `--csv`와 `--registry`로 지정한다. 이 경로는 Git 체크아웃과 컨테이너 밖에 있다.

```powershell
cd server-api
$env:DATABASE_URL = "postgresql+psycopg://mashlab:mashlab@127.0.0.1:5432/jmeter_cli_check"
python scripts/jmeter_accounts.py provision --count 10
python scripts/jmeter_accounts.py list --count 10
python scripts/jmeter_accounts.py expire --count 10
python scripts/jmeter_accounts.py purge --count 10 --dry-run
python scripts/jmeter_accounts.py purge --count 10
```

`expire`는 해당 번호의 세션을 끊고 CSV의 토큰 칸을 비운다. `purge`는 기록된 ID와 이메일이 일치하는 계정만 지운다. 그 계정이 들어 있는 모임은 멤버가 모두 기록된 테스트 계정일 때만 함께 지운다. 다른 계정이 있으면 계정과 모임을 그대로 둔다. `--dry-run`은 지울 대상만 출력한다.

운영 DB 이름이면 `--confirm-production` 없이는 실행되지 않는다. 그 옵션은 별도 승인 뒤에만 쓴다.

메일이 필요한 일반 계정을 쓸 때만 `prepare-tokens.ps1`를 쓴다. 부하 계획 안에서는 로그인과 OTP 재발송을 호출하지 않는다.

```powershell
cd tests\load\jmeter
Copy-Item data\users.example.csv data\users.csv
.\prepare-tokens.ps1 -BaseUrl http://127.0.0.1:8000
```

`data/users.csv`는 커밋하지 않는다.

## 실행

`JMETER_HOME` 또는 PATH에 `jmeter.bat`이 있어야 한다. Java는 21을 쓴다.

```powershell
cd tests\load\jmeter
.\run.ps1 -Plan smoke -BaseUrl http://127.0.0.1:8000
.\run.ps1 -Plan api -BaseUrl http://127.0.0.1:8000 -Users 1,10,30,50
.\run.ps1 -Plan ai -BaseUrl http://127.0.0.1:8000 -Meetings 1
.\run.ps1 -Plan ai -BaseUrl http://127.0.0.1:8000 -Meetings 3
.\run.ps1 -Plan ai -BaseUrl http://127.0.0.1:8000 -Meetings 5
.\run.ps1 -Plan cleanup -BaseUrl http://127.0.0.1:8000
```

보고서는 `results\<plan>-<시각>\html\index.html`이다. 스크립트가 보고서 디렉터리를 비운 뒤 `jmeter -n -t ... -l results.jtl -e -o html`을 호출한다.

| 계획 | 기본값 |
|---|---|
| api 동시 사용자 | 1, 10, 30, 50. `-Users 10`처럼 일부만 지정 가능 |
| api 램프 | 사용자 수와 같은 초. `-RampSec`로 변경 |
| api 시간 | 60초. 3분 유예 안이라 상태는 `COLLECTING`이고 시간 제출은 200. 투표 샘플은 건너뜀 |
| api 투표까지 | `-DurationSec 300` 이상. 유예 뒤 `VOTING`이면 제출은 멈추고 `PUT /votes/me`만 반복 |
| ai 모임 수 | `-Meetings 1`, `3`, `5`. 스레드 수와 같다 |
| ai 시간 상한 | 480초. 3분 유예 + 조율 대기 + AI 대기를 포함한다 |

동시 사용자는 스레드 수다. RPS를 고정하지 않는다. 50명 테스트 전에 1명, 10명, 30명 순서로 본다. AI는 1개 다음 3개, 그다음 5개다.

부하 루프는 `Authorization: Bearer`만 보낸다. `/v1/auth/login`, `/login/verify`, `/login/resend`는 호출하지 않는다.

## 시나리오

### smoke

토큰이 비어 있으면 `GET /v1/auth/me`가 실패한다. 로그인으로 우회하지 말고 `prepare-tokens.ps1`를 먼저 실행한다.

### api-load

1. setUp: CSV 첫 계정(`ownerToken`)이 공유 모임 1개를 만든다.
2. 각 사용자는 자기 모임을 한 번 만들고, 첫 계정이 아니면 공유 코드로 참여한다. 참여 응답 409에 `이미`가 있으면 재실행으로 보고 성공으로 센다. `가득`은 실패다.
3. 반복: 모임 목록, 공유 모임 상세. 스레드 하나는 CSV 한 행을 끝까지 유지한다. 루프마다 다음 행을 읽지 않는다.
4. 상태가 `COLLECTING`일 때만 빈 `available` 제출(나머지 범위 전부 가능). 유예가 끝나 상태가 `VOTING`이 되면 제출은 하지 않는다.
5. 상태가 `VOTING`일 때만 빈 투표 `{candidateIds:[]}`.
6. tearDown: CSV 계정이 방장(`role=OWNER`)인 모임만 `expectedRevision`으로 삭제한다.

`-Plan cleanup`은 setUp과 부하 루프를 건너뛰고 tearDown만 실행한다. 중간에 끊긴 모임을 지울 때 쓴다.

### ai-load

스레드 i의 방장은 CSV i행, 참여자는 i+모임수 행이다. 모임마다 아래 샘플이 순서대로 남는다.

| 샘플 | 시간 | 성공 |
|---|---|---|
| `create-and-submit` | 생성, 참여, 양쪽 시간 제출 | 생성 201, 참여 201, 제출 200 |
| `grace-phase` | 서버 `graceUntil`을 본 뒤 그 시각까지 대기. 약 3분 | `graceUntil`이 설정됨 |
| `coordinate-phase` | 유예 종료 후 최대 120초. 조회가 마감·조율을 유도 | 상태 `VOTING`·`CONFIRMED` 또는 후보 1개 이상. `FAILED`는 실패 |
| `ai-phase` | 최대 90초. 서버 AI 제한은 약 65초 | `aiSummary`가 비어 있지 않음 |
| `delete-meeting` | 그 모임을 방장이 삭제 | HTTP 200 |

부모 샘플 시간이 구간 시간이다. 하위 샘플(`GET collection poll`, `GET candidates poll`)이 HTTP 지연이다. 조율 성공률은 `coordinate-phase` 성공 비율, AI 요약 제공률은 `ai-phase` 성공 비율이다. 유예 대기는 서버가 내려준 `graceUntil`까지다. 테스트 PC 시각이 서버와 몇 분 이상 다르면 이 대기가 짧아지거나 길어진다.

## 보고서에서 보는 값

HTML Statistics 표 기준이다.

| 항목 | 위치 |
|---|---|
| 응답시간 | Average, Median, Min, Max |
| P95, P99 | 90th, 95th, 99th pct. 부모 라벨과 poll 라벨을 구분해서 본다 |
| TPS | Throughput |
| 오류율 | Error % |

api 60초 실행의 투표 행은 없다. 투표 행은 `-DurationSec 300` 실행에서 `PUT /v1/meetings/.../votes/me`로 본다.

## 운영 부하 중단 기준

`run.ps1`는 호스트가 `oranganman.site` 또는 `www.oranganman.site`이면 `-ConfirmProduction` 없이 실행을 거절한다. 운영 실행은 별도 승인이 난 뒤에만 한다. 승인된 스레드 수를 넘기지 않는다.

`-ConfirmProduction`이 있을 때만 `prodGuard`가 켜진다.

- 샘플 20개 이후 오류율 5% 초과 → 테스트 중지
- 샘플 20개 이후 5xx 비율 1% 초과 → 테스트 중지
- 5xx이면서 15초보다 느린 응답 → 즉시 중지
- `grace-phase`, `coordinate-phase`, `ai-phase`의 실패는 비즈니스 결과라 오류율에 넣지 않는다. 이 구간의 HTTP 200 poll도 오류로 세지 않는다. 같은 구간 안의 5xx poll은 5xx 비율과 15초 즉시 중지에 넣는다

## Grafana

대시보드 파일은 `infra/grafana/dashboards/potato-meet-monitoring.json`이다. 제목은 `Potato Meet - Performance Monitoring`, uid는 `potatomeet-perf`라 기존 운영 대시보드를 덮어쓰지 않는다. Import와 검증 순서는 `infra/grafana/dashboards/README.md`에 있다. `prometheus.yml`은 수정하지 않는다.

`status` 라벨은 `2xx`/`4xx`/`5xx`다. P95·P99의 정밀 시계열은 `http_request_duration_highr_seconds`이고 SSE를 빼지 못한다. SSE를 빼는 줄은 `http_request_duration_seconds`이며 버킷이 0.1초, 0.5초, 1초다.

Qwen CPU·RAM은 대시보드의 Qwen 행이 cAdvisor로 본다. 분석 시간, 요약 제공률, 동시 처리로 생략된 요청은 Prometheus에 없다. `ai-load.jmx`의 `grace-phase`, `coordinate-phase`, `ai-phase`로 본다.

## 데이터 정리

```powershell
.\run.ps1 -Plan cleanup -BaseUrl http://127.0.0.1:8000
```

CSV 계정이 방장인 Potato Meet 모임만 삭제한다. 멤버로만 들어간 모임, 레거시 모임, 다른 사람 모임은 지우지 않는다. AI 계획은 모임마다 마지막에 방장이 삭제한다. cleanup은 AI 도중 프로세스가 죽은 뒤에 남은 방장 모임을 지울 때 다시 실행한다.

토큰을 다시 받으려면 `data/users.csv`의 해당 `token` 칸을 비운 뒤 `prepare-tokens.ps1`를 한 번만 실행한다. 칸을 비우기 전에 기존 세션을 서버에서 지우지 않는다. 부하 계획 안에서는 재발급하지 않는다.
