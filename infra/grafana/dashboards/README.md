# Grafana 대시보드

파일: `potato-meet-monitoring.json`

제목은 `Potato Meet - Performance Monitoring`, uid는 `potatomeet-perf`다. 운영에 있는 `Our Project Monitoring`(uid `ad6lxlh`)과는 다른 대시보드라 Import해도 그 화면을 덮어쓰지 않는다. 화면은 접을 수 있는 행 다섯 개다. 핵심 수치는 Stat 또는 Gauge, 시간 변화는 Time series다. Prometheus, Grafana, exporter, Compose, API, DB는 바꾸지 않았다. 운영 Import와 커밋은 별도 승인 전이다.

## Import

Grafana 13.2에서 이 파일은 일반 대시보드 JSON(`schemaVersion` 39)이다. `docs/grafana_jsonv_file`은 기존 운영 대시보드의 v2 저장본이고, 이 파일의 대상이 아니다.

1. 승인 전에는 로컬 Grafana(`127.0.0.1:3000`)에만 올린다. 운영 `https://grafana.oranganman.site`에는 올리지 않는다.
2. Dashboards → New → Import.
3. `infra/grafana/dashboards/potato-meet-monitoring.json`을 업로드한다.
4. Prometheus를 고른다. 이 JSON의 datasource uid는 기존 운영 값 `fg1ezzp7mn5z4b`다. 로컬 UID가 다르면 Import 화면에서 Prometheus를 다시 지정한다.
5. uid `potatomeet-perf`로 저장한다. 이름 충돌 경고가 나면 기존 `ad6lxlh`를 고른 것이니 중단한다.
6. 대시보드 목록에 `Our Project Monitoring`과 `Potato Meet - Performance Monitoring`이 둘 다 있는지 확인한다.

## 화면 구성

행은 `collapsed: false`로 둔다. 제목 왼쪽 화살표로 접힌다. 접히면 그 행의 패널만 숨는다.

| 행 | 지금 값 | 추이 |
|---|---|---|
| Server Overview | 호스트 CPU, 호스트 RAM, 디스크, pg_up | 같은 네 식의 Time series |
| API Performance | RPS, 평균 응답, P95, P99, 5xx 오류율 | RPS, 평균, P95, P99, 5xx 오류율, 5xx 건수, 4xx 건수 |
| PostgreSQL | 전체 연결 수, potato_server_v2 연결 수, Active, 최대 연결 사용률 | 같은 네 식 |
| Docker Containers | 컨테이너별 CPU, RAM | 같은 두 식 |
| Qwen AI Monitoring | CPU(호스트 대비 %), RAM(GiB), CPU 코어 수 | CPU %, RAM GiB |

지금 값 패널은 마지막 점을 쓴다. 추이 패널의 PromQL은 기존 패널과 같다. 새로 만든 식은 전체 연결 수 `sum(pg_stat_database_numbackends)`와 Qwen cgroup뿐이다. 전체 연결 수는 최대 연결 사용률의 분자와 같은 메트릭이다.

색은 표시용이다. 제품 SLO로 정한 값이 아니다.

| 값 | 정상 | 주의 | 위험 |
|---|---|---|---|
| 호스트 CPU·RAM, 디스크, DB 사용률 | 70% 미만 | 70% | 85% |
| Qwen CPU (호스트 대비) | 50% 미만 | 50% | 80% |
| 응답시간 | 500ms 미만 | 500ms | 1500ms |
| 5xx 오류율 | 1% 미만 | 1% | 5% |
| pg_up | 1 |  | 1 미만 |
| 건수, GiB, 코어 수 | 색 구간 없음 |  |  |

건수와 GiB에 위험 색을 넣지 않은 이유는 기준이 되는 상한이 수집 메트릭에 없기 때문이다.

## 유지한 패널

| 패널 | 메트릭 |
|---|---|
| CPU 사용률 (%) | `node_cpu_seconds_total` |
| RAM 사용률 (%) | `node_memory_MemAvailable_bytes`, `node_memory_MemTotal_bytes` |
| PostgreSQL potato_server_v2 연결 수 | `pg_stat_database_numbackends{datname="potato_server_v2"}` |
| FastAPI 초당 요청 수 | `http_requests_total` |
| FastAPI 4xx 오류 | `http_requests_total{status="4xx"}` |
| FastAPI 5xx 오류 | `http_requests_total{status="5xx"}` |
| FastAPI 평균 응답시간 (ms) | `http_request_duration_seconds_sum`, `_count` |

이 식은 지금 운영 대시보드에 들어 있는 식과 같다. `status`는 `prometheus-fastapi-instrumentator` 8.1.0 기본값이라 `200`이 아니라 `2xx`/`4xx`/`5xx`다.

## 추가한 패널

| 패널 | 식의 근거 |
|---|---|
| FastAPI P95 / P99 (ms) | 아래 SSE 절 |
| FastAPI 5xx 오류율 (%) | `status="5xx"` / 전체. 요청은 있는데 5xx 시계열이 없으면 0. `http_requests_total`이 없으면 No data |
| PostgreSQL 최대 연결 대비 사용률 (%) | `sum(pg_stat_database_numbackends) / sum(pg_settings_max_connections)`. 분자는 전체 DB |
| PostgreSQL Active 연결 수 | `sum(pg_stat_activity_count{datname="potato_server_v2",state="active"})` |
| 서버 디스크 사용률 (%) | `node_filesystem_avail_bytes` / `node_filesystem_size_bytes`. tmpfs·overlay 제외 |
| 컨테이너 CPU 사용률 (호스트 대비 %) | `container_cpu_usage_seconds_total`를 `name`으로 합쳐 호스트 CPU 개수로 나눔. limit 대비가 아님 |
| 컨테이너 RAM 사용률 (호스트 대비 %) | `container_memory_working_set_bytes`를 `name`으로 합쳐 호스트 메모리로 나눔. limit 대비가 아님 |
| PostgreSQL Exporter 연결 상태 | `pg_up` |

최대 연결 사용률의 분자는 `datname` 조건이 없다. `pg_stat_database`는 접속한 DB와 관계없이 인스턴스의 모든 데이터베이스 행을 주므로, `postgres`·`template0`·`template1`·`potato_server_v2` 연결이 함께 더해진다. 분모 `sum(pg_settings_max_connections)`는 인스턴스 상한이다. `sum`은 라벨을 지워서, settings 메트릭에 `server` 라벨이 있어도 나눗셈이 맞게 붙는다. exporter가 하나일 때의 값과 같다.

`potato_server_v2` 연결 수와 Active 연결 수는 그 필터를 유지한다. Active는 `state="active"`만 모으고 사용자·애플리케이션 라벨은 합친다.

컨테이너 CPU·RAM 패널 제목에 호스트 대비임을 적었다. CPU limit·memory limit으로 나누지 않는다. limit이 없는 컨테이너는 그 메트릭이 0이라 비율로 쓰면 깨진다.

## 0과 No data

수집이 된 뒤의 0과, 메트릭이 없는 경우를 나누려고 `or vector(0)`으로 패널 전체를 채우지 않는다.

- 5xx 오류율: 분모인 `http_requests_total`이 있을 때만 계산한다. 5xx 라벨이 아직 없으면 분자를 0으로 본다. 스크랩이 없으면 분모가 비어 No data다.
- `pg_up`: 1은 DB 연결 성공, 0은 exporter는 떠 있고 DB 연결은 실패. 스크랩이 없으면 시계열 자체가 없어 No data다.
- Active 연결: exporter가 0건을 게이지로 보낸다. 프로세스가 안 긁히면 No data다.
- P95/P99, 디스크, 컨테이너: 해당 시계열이 없으면 No data다. 응답시간 0으로 바꾸지 않는다.

## SSE를 평균·백분위에서 나눌 수 있는가

나눌 수 있는 메트릭과 없는 메트릭이 다르다. 서버 코드는 바꾸지 않았다.

`Instrumentator()` 기본값(`prometheus-fastapi-instrumentator` 8.1.0):

- `http_request_duration_highr_seconds`는 버킷이 0.01초부터 60초까지라 백분위에 맞다. **라벨이 없다.** SSE를 뺄 수 없다.
- `http_request_duration_seconds`는 `handler`, `method`가 있다. SSE 핸들러는 `GET /v1/meetings/{room_id}/events`라서 `handler="/v1/meetings/{room_id}/events"`로 뺄 수 있다. 버킷은 **0.1초, 0.5초, 1초, +Inf**뿐이라 P95/P99가 거칠다.
- 스트리밍을 빼는 옵션 `should_exclude_streaming_duration` 기본값은 false다. SSE는 연결이 끝날 때까지의 시간이 두 히스토그램에 들어간다. 앱이 SSE를 붙잡고 있으면 전체 P95/P99가 길어진다. JMeter 계획은 SSE를 호출하지 않는다.

P95·P99 패널은 두 줄을 같이 그린다.

- `전체 (SSE 포함)`: highr
- `SSE 제외 (버킷 0.1/0.5/1초)`: handler를 뺀 lowr

`/metrics`의 handler 문자열이 위와 다르면 두 번째 줄이 전체와 같거나 비어 있다. 그때는 그 페이지의 `handler` 값으로 식을 맞춘다.

## Qwen 자원

Qwen은 컨테이너가 아니다. `infra/systemd/conditional-ok-qwen.service`는 `WantedBy=multi-user.target`인 systemd 서비스라 cgroup은 `/system.slice/conditional-ok-qwen.service`다. cAdvisor 0.55가 이 cgroup을 긁으면 `id`에 그 경로가 있다. `name`은 alias가 있을 때만 `conditional-ok-qwen.service`다. alias가 없으면 `name` 시계열은 없다.

쿼리는 같은 시계열을 두 번 세지 않도록 `or`로 묶는다. `id`가 있으면 그것을 쓰고, 없을 때만 `name`을 쓴다. 정규식의 리터럴 점은 `[.]`다. PromQL 문자열의 `\.`는 이스케이프가 아니라 파싱 오류다. `name="conditional-ok-qwen.service"`는 정규식이 아니라 완전 일치라 점을 그대로 둔다.

- CPU %: `100 * sum(rate(container_cpu_usage_seconds_total{id 또는 name}[5m])) / scalar(count(node_cpu_seconds_total{job="node-exporter",mode="idle"}))`
- RAM GiB: `sum(container_memory_working_set_bytes{id 또는 name}) / 1024 / 1024 / 1024`
- 코어 수: 위 CPU 식에서 100과 호스트 나눗셈을 뺀 `sum(rate(...[5m]))`. `cpu` 라벨은 `sum`이 합친다.

둘 다 없으면 패널은 No data다. 0으로 바꾸지 않는다. `conditional-ok-qwen-proxy.service`는 다른 유닛이라 이 패널에 넣지 않는다.

## 수집하지 않는 AI 지표

아래 넷은 Prometheus에 없다. 패널을 만들지 않았다. 이번 측정은 JMeter `ai-load.jmx`가 대신한다. `ai-phase` 성공이 요약 제공, 그 샘플러 시간이 처리시간이다. 조율 성공은 `coordinate-phase`다. 계측을 넣는 것은 API 변경이라 이번 작업에 포함하지 않는다.

| 지표 | 지금 | 나중에 넣을 위치 |
|---|---|---|
| AI 요청 횟수 | `enqueue_ai_summary`가 스레드만 시작한다. `http_requests_total`은 조율 API 전체라 AI 호출 수가 아니다 | `schedule/ai_summary.py`의 enqueue에서 Counter 1회 |
| AI 처리시간 | `qwen_client.chat_completion`은 락 1개, httpx 60초, 전체 65초 제한만 있다. Histogram이 없다 | 락을 잡은 뒤 llama.cpp 호출을 감싸는 Histogram |
| AI 요약 성공률 | 성공은 `schedule_runs.ai_summary`가 NULL이 아닌 것. 실패는 타임아웃·연결 실패·잘못된 응답이고 컬럼은 NULL로 남는다. 카운터가 없다 | `fill_ai_summary`에서 성공·실패 Counter. 성공률은 성공 / (성공+실패) |
| 동시 처리로 생략된 요청 | 프로세스 안 락이 이미 잡혀 있으면 `QwenBusy`다. 큐는 없다. `ai_summary skipped busy` 로그만 남고 재시도하지 않는다 | `except QwenBusy`에서 Counter |

SSE를 뺀 정밀 백분위도 만들지 않았다. highr에 handler가 없고, 라벨을 넣는 것은 API 계측 변경이다. 컨테이너 메모리 limit 대비 사용률도 만들지 않았다. limit이 없으면 `container_spec_memory_limit_bytes`가 0이다.

## 확인한 출처와 확인하지 못한 것

운영 대시보드가 이미 그리는 시계열은 그 식 그대로 유지했다. FastAPI 라벨은 이 PC에 설치된 instrumentator 8.1.0 소스와 맞다. PostgreSQL 메트릭 이름은 `prometheuscommunity/postgres-exporter` 기본 컬렉터다. `settings`, `stat_activity`, `stat_database`는 기본값이 켜져 있고, `pg_up`은 exporter가 항상 만든다. cAdvisor 이미지는 `ghcr.io/google/cadvisor:0.55.0`이다. 컨테이너 패널은 `container_cpu_usage_seconds_total`, `container_memory_working_set_bytes`의 `name` 라벨을 쓴다. node-exporter 디스크는 기본 filesystem 컬렉터다. compose가 filesystem 컬렉터를 끄지 않는다.

## cAdvisor와 Docker 29.9.3

운영 Docker 29.9.3은 containerd snapshotter를 쓴다. `docker info`의 스토리지 드라이버는 overlay2가 아니라 `overlayfs`다.

기존 `gcr.io/cadvisor/cadvisor:v0.47.0`은 overlay2·aufs·devicemapper의 layerdb(`/var/lib/docker/image/<driver>/layerdb/mounts/<id>/mount-id`)로 컨테이너 파일시스템을 찾는다. overlayfs에는 그 파일이 없다. 핸들러 생성이 실패하면 Docker 컨테이너 alias가 붙지 않고, Prometheus `name`은 비어 있거나 cgroup 이름만 남는다. `name!=""`만으로는 컨테이너가 안 나오거나 No data다.

`ghcr.io/google/cadvisor:0.55.0`은 드라이버가 `overlayfs`이면 containerd 네임스페이스 `moby`에서 루트 경로를 읽는다. 이때 `name`은 Docker 컨테이너 이름에서 앞의 `/`를 뺀 값이다. Docker 컨테이너 패널은 이 `name`만 쓴다. `id`는 cgroup 경로(`/system.slice/docker-<id>.scope` 형태일 수 있음)라 그 패널에는 쓰지 않는다. systemd 서비스인 Qwen은 위 Qwen 자원 절처럼 `id`를 쓴다. CPU 시계열은 `cpu` 라벨로 코어마다 나뉘므로 `sum by (name)`으로 합친다. `name="/"`, 빈 이름, `.slice`, `.scope`는 호스트 cgroup이라 제외한다.

볼륨(`/`, `/var/run`, `/sys`, `/var/lib/docker`, `/dev/disk`), `privileged: true`, `monitoring-net`, 컨테이너 이름 `cadvisor`, Prometheus 대상 `cadvisor:8080`은 바꾸지 않았다. 이 이미지 변경을 운영에 다시 적용하는 것과 커밋은 별도 승인 전이다. 운영에서 이미 0.55.0으로 띄워 확인한 내용만 저장소에 맞춘 것이다.

이 PC에서는 Docker 데몬이 꺼져 있고 Prometheus 포트가 호스트에 없어, 운영 `/metrics`를 직접 긁어 보지는 못했다. `postgres-exporter`와 `node-exporter` 이미지는 `latest`라 예전에 받아 둔 이미지에 시계열이 없으면 해당 패널만 No data다. 그 경우 0으로 바꾸지 말고 exporter `/metrics`에서 이름을 확인한다.

## 검증

JSON 유효성과 PromQL 괄호·따옴표, 그리고 아래 식의 의미는 저장소에서 확인했다. Grafana에 Import 하는 동작은 이 환경에서 실행하지 않았다. 운영 적용 전이다.

Import 뒤에 볼 것:

1. 목록에 `Our Project Monitoring`이 그대로 있고, 새 대시보드 제목이 `Potato Meet - Performance Monitoring`이다. URL uid는 `potatomeet-perf`다.
2. Explore에서 다음 셋을 같은 시각에 실행한다.
   - `sum(pg_stat_database_numbackends{datname="potato_server_v2"})`
   - `sum(pg_stat_database_numbackends)`
   - `sum(pg_stat_activity_count{datname="potato_server_v2",state="active"})`
   - `sum(pg_settings_max_connections)`
3. 전체 연결 수는 `potato_server_v2` 연결 수 이상이다. Active는 `potato_server_v2` 연결 수 이하다. 사용률 패널은 `100 * 전체 연결 / max_connections`와 같다.
4. 컨테이너 CPU 한 줄이 약 한 코어면, 호스트 코어 수로 나눈 퍼센트다. 100%는 호스트 CPU를 모두 쓴 상태이지, 컨테이너 limit을 채운 상태가 아니다. RAM도 호스트 메모리 대비다.
5. `pg_up`이 1이면 exporter가 DB에 연결된 것이다. 패널이 No data면 스크랩 실패다. 0이면 exporter는 떠 있고 DB 연결은 실패다.
6. 요청이 있는 동안 5xx가 없으면 오류율은 0이다. FastAPI 메트릭 자체가 없으면 No data다. P95가 비어 있으면 그 구간에 요청 샘플이 없는 것이다.
7. 행 다섯 개가 펼쳐진 채로 열리고, 제목으로 접을 수 있다. 각 행의 Stat·Gauge와 Time series가 같은 숫자를 가리킨다.
8. Explore에서 `container_cpu_usage_seconds_total{id=~"/system[.]slice/conditional-ok-qwen[.]service"}` 또는 `{name="conditional-ok-qwen.service"}`가 있으면 Qwen CPU·RAM·코어가 채워진다. 둘 다 없으면 그 행만 No data다. AI 요청 수·처리시간·성공률·생략 횟수 패널은 없다. Docker CPU·RAM의 cgroup 제외는 `name!~".+[.](slice|scope)"`다.
