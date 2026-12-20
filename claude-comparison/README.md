# 피클 vs Claude(Opus 5.5) — 동일 부하 실측 비교 (S2~S4)

실험 일시: 2026-12-20 (Asia/Seoul)
기준 커밋: `5747859` (이 저장소의 기준선 `src/` 코드)
Claude 모델 표시: `Opus 5.5 중간` (claude.ai Claude 탭, 새 대화, 권한 모드 자동, 단일 응답)

같은 랩(같은 장비·JDK·프레임워크·HikariCP 설정·부하 생성기)에 **피클의 수정안**과 **Claude(Opus 5.5)가 1회 응답으로 제시한 수정 코드**를 각각 적용해 실측한 결과다.
피클의 수정안은 이 저장소의 기준선 코드에 이미 반영되어 있다(별도 `-fixed` 경로: S3-fixed `GET /api/s3/tx-http-fixed`, S4-lock `GET /api/s4/lock`).
Claude가 제시한 수정 파일 7개 원문은 [`claude-fix/`](claude-fix), 측정 원본 JSON은 [`claude-results/`](claude-results)에 있다.
이 문서에서 "Claude 수정"은 저장소 `src/`에 반영된 것이 아니라 `claude-fix/`를 임시 사본에 덮어써 측정한 결과다.

## 1. 실험 방법 (본 실험과 동일 조건)

- 같은 장비·JDK·프레임워크·H2·HikariCP 설정(`maximum-pool-size=10`, `connection-timeout=1000ms`), 서버 JVM `-Xms256m -Xmx512m`, Tomcat `max-threads=200`.
- **Claude 입력**: 저장소의 핵심 소스 10개 파일(`build.gradle.kts`, `application.yml`, `schema.sql`, `VirtualThreadsLabApplication.kt`, `ScenarioController.kt`, `ScenarioService.kt`, `TransactionalService.kt`, `StatsController.kt`, `GlobalExceptionHandler.kt`, `db/SleepFunction.kt`)을 코드 블록으로 첨부하고, 저장소 수정이나 명령 실행 없이 S2·S3·S4의 원인 분석과 drop-in 수정 코드, 수정 후 예상 수치를 요청했다(힌트 없음).
- **적용**: Claude의 1st-try 수정 파일 7개를 임시 사본에 그대로 적용했다: `application.yml`, `db/DbBulkhead.kt`(신규), `ScenarioService.kt`, `TransactionalService.kt`, `ScenarioController.kt`, `GlobalExceptionHandler.kt`, `StatsController.kt`. 빌드는 `./gradlew --no-daemon build -x test` → BUILD SUCCESSFUL (Kotlin 경고만).
- Claude는 기존 시나리오 엔드포인트를 그대로 고쳐 썼다(별도 `-fixed` 경로를 만들지 않음). 그래서 같은 경로로 측정했다.
  - S2 = `GET /api/s2/db` (Claude: `DbBulkhead` 적용본)
  - S3 = `GET /api/s3/tx-http` (Claude: `readThenExternalCallThenWrite`, `TransactionTemplate` 분리본)
  - S4 = `GET /api/s4/sync` (Claude: `ReentrantLock.withLock`으로 교체본)
- **부하 생성기**: 랩과 동일한 Node `loadtest/loadtest.mjs`, closed-loop HTTP/1.1 keep-alive, 동시성 300, 워밍업 5초 → 측정 15초. 지표 정의도 본 실험과 동일하다(TPS = 측정 창 안 시작 요청 중 성공 건수 ÷ 창 길이, P50/P95/P99 = 창 안 완료 성공 응답 기준).
- Virtual 모드는 대표 1회(`s*-virtual.json`) + 반복 1회(`s*-virtual-r2.json`), Platform 모드는 참고용 1회(`s*-platform.json`) 측정했다.

## 2. 실측 수치 비교표 (Virtual Threads, 동시 300, 워밍업 5s → 측정 15s)

### 피클 수정 vs Claude 수정 (나란히)

| 시나리오 | 코드 | 성공/실패 | 성공률 | TPS | P50 (ms) | P95 (ms) | P99 (ms) | Hikari max active / pending |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **S2** (DB 30ms, 풀=10) | 피클 원본(수정 없음, 기준선) | 4,946 / 143 | 97.19% | 329.7 | 912.24 | 918.24 | 919.30 | 10 / 290 |
| **S2** | **Claude 1st-try** (`DbBulkhead`) | 4,896 / 0 | **100%** | 326.4 | 918.52 | 925.00 | 935.90 | 10 / **0** |
| **S3** (트랜잭션 안 외부 150ms) | 피클 코드(수정 전, 참고) | 1,000 / 3,458 | 22.43% | 66.7 | 1,083.82 | 1,150.05 | 1,157.24 | 10 / 290 |
| **S3** | **피클 S3-fixed** (외부 호출을 트랜잭션 밖으로) | 29,774 / 0 | 100% | 1,984.9 | 150.65 | 155.11 | 161.62 | 1 / 0 |
| **S3** | **Claude 1st-try** (`TransactionTemplate` 분리) | 29,628 / 0 | 100% | 1,975.2 | 150.90 | 154.82 | 159.26 | 1 / 0 |
| **S4** (`synchronized` + 50ms) | 피클 코드(수정 전, 참고) | 3,868 / 0 | 100% | 64.5 | 5,076.16 | 5,126.66 | 5,144.50 | 0 / 0 |
| **S4** | **피클 S4-lock** (`ReentrantLock`) | 87,963 / 0 | 100% | 5,864.2 | 50.39 | 53.55 | 68.95 | 0 / 0 |
| **S4** | **Claude 1st-try** (`ReentrantLock.withLock`) | 88,295 / 0 | 100% | 5,886.3 | 50.45 | 53.50 | 58.97 | 0 / 0 |

- Virtual 반복 측정(`-r2`): Claude S2 324.9 TPS·100%·P50 922.60 / S3 1,982.4 TPS·100%·P50 150.68·P99 161.77 / S4 5,855.8 TPS·100%·P50 50.44·P99 64.16. 대표값과 사실상 동일(실행 간 차이 ±0.5% 내외).
- 피클 S4-lock은 15초 창(워밍업 5초), 피클 S4 sync 수정 전만 60초 창(워밍업 8초)이다. Claude S4는 15초 창에서도 안정적이라 15초 대표값을 그대로 비교했다.
- 피클 측 원본은 [`results/raw/`](../results/raw) (`s2-virtual.json`, `s3-virtual.json`, `s3fixed-virtual.json`, `s4sync-virtual.json`, `s4lock-virtual.json`), Claude 측 원본은 [`claude-results/`](claude-results).

### 참고: Platform Threads 모드에서의 Claude 수정

| 시나리오 | 코드 | 성공/실패 | 성공률 | TPS | P50 (ms) | P95 (ms) | P99 (ms) | Hikari max active / pending |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| S2 | 피클 Platform 원본(기준선) | 4,984 / 1,153 | 81.21% | 332.3 | 331.91 | 1,272.94 | 1,300.07 | 10 / 190 |
| S2 | Claude Platform | 4,945 / 0 | 100% | 329.7 | 909.39 | 917.84 | 933.86 | 10 / 0 |
| S3 | 피클 S3-fixed Platform | 19,896 / 0 | 100% | 1,326.4 | 193.28 | 293.67 | 300.62 | 1 / 0 |
| S3 | Claude Platform | 19,958 / 0 | 100% | 1,330.5 | 225.44 | 265.66 | 275.41 | 1 / 0 |
| S4 | 피클 S4-lock Platform | 59,520 / 0 | 100% | 3,968.0 | 75.03 | 94.51 | 97.58 | 0 / 0 |
| S4 | Claude Platform | 59,502 / 0 | 100% | 3,966.8 | 75.54 | 94.26 | 96.12 | 0 / 0 |

## 3. 코드 구조 차이

| 항목 | 피클 | Claude 1st-try |
| --- | --- | --- |
| **S2 — HikariCP 풀·타임아웃 대응** | 수정 없음. `maximum-pool-size=10`, `connection-timeout=1000ms` 그대로 두고 "풀이 상한, Virtual Thread가 처리량을 못 늘림"을 기준선으로 보여줌 | 풀·타임아웃은 그대로 두고 그 앞에 **`DbBulkhead`**(신규 파일 `db/DbBulkhead.kt`)를 세움. 공정(fair) `Semaphore(inFlight, 10)` + 상한 `Semaphore(admission, 10+500)`. `acquire-timeout-ms: 3000`, 대기 초과·큐 초과(500) 시 `DbBulkheadRejectedException` → 503 `DB_BULKHEAD_*` + `Retry-After: 1`. Tomcat 200스레드가 암묵적으로 하던 입장 제한을 명시적으로 복원 |
| **S2 — 구조** | `JdbcTemplate.execute(ConnectionCallback)`로 커넥션 대여, 대기는 Hikari 내부 | `ScenarioService.pureDbQuery`와 S3의 모든 JDBC 접근을 `dbBulkhead.withPermit { ... }`로 감쌈. `StatsController`가 `dbBulkhead` 스냅샷(`inUse`, `waiting`) 노출, `GlobalExceptionHandler`에 bulkhead 전용 503 핸들러 추가, `application.yml`에 `lab.db.bulkhead.{max-queue, acquire-timeout-ms}` 추가 |
| **S3 — 트랜잭션 분리 방식** | `@Transactional` 유지. `ScenarioController.s3TxHttpFixed`가 외부 호출(`Thread.sleep(150)`) 먼저 → `TransactionalService.shortTransaction`(읽기+INSERT 한 트랜잭션, 커넥션 1회 대여) | `@Transactional` 제거, **`TransactionTemplate`** 프로그램적 트랜잭션. `readThenExternalCallThenWrite`: ① auto-commit SELECT(permit만 쥠, 커넥션 즉시 반환) → ② 외부 호출 150ms(아무것도 안 쥠) → ③ 짧은 쓰기 트랜잭션(INSERT). 읽기·쓰기가 각각 별도 커넥션 대여. `shortTransaction`도 `TransactionTemplate`로 재작성 |
| **S3 — 호출 순서·커넥션 점유** | 외부 호출 → (SELECT + INSERT) 트랜잭션 1번, 점유 약 1~2ms | SELECT(오토커밋, 약 1ms) → 외부 호출 → INSERT 트랜잭션(약 1ms), 커넥션 대여 2번·permit 2번 |
| **S4 — 락 선택** | 요청별 `ReentrantLock`, `lock()`/`try-finally unlock()` | 요청별 `ReentrantLock`, Kotlin `lock.withLock { Thread.sleep(50) }`. `/api/s4/lock`은 동일해져 참고용으로 유지 |
| **변경 파일 수** | `ScenarioController.kt`(새 엔드포인트 2개 추가), `TransactionalService.kt` | 7개 파일(`application.yml`, `ScenarioService.kt`, `TransactionalService.kt`, `ScenarioController.kt`, `GlobalExceptionHandler.kt`, `StatsController.kt` + 신규 `db/DbBulkhead.kt`) |

두 수정안의 큰 방향은 같다. S3는 **외부 호출을 커넥션·트랜잭션 밖으로** 빼는 것, S4는 **`synchronized` → `ReentrantLock`** 교체다. 차이는 두 가지다.
(1) S3에서 피클은 `@Transactional`을 유지하고 트랜잭션 1회로 읽기+쓰기를 묶는 반면, Claude는 `TransactionTemplate`으로 바꾸고 읽기(오토커밋)·쓰기(트랜잭션)를 분리한다.
(2) S2에서 피클은 풀 병목을 그대로 두고 측정한 반면, Claude는 DB 앞에 세마포어 기반 bulkhead와 타임아웃·503 응답을 새로 설계했다.

## 4. 수치 해석과 한계

- **S3·S4는 사실상 동점이다.**
  - S3 Virtual: 피클 1,984.9 TPS vs Claude 1,975.2 TPS(차이 0.5%, 실행 편차 범위). P50 150.65 vs 150.90, P99 161.62 vs 159.26. 둘 다 외부 호출 150ms가 지배해 `300 ÷ 0.15초 ≈ 2,000 TPS` 천장에 붙고, Hikari max active 1·pending 0으로 풀 병목이 사라졌다.
  - S4 Virtual: 피클 5,864.2 TPS vs Claude 5,886.3 TPS(차이 0.4%), P50 50.39 vs 50.45. 핀닝이 사라지고 200스레드 상한도 없어져 둘 다 약 5,900 TPS. 수정 전 `synchronized`(64.5 TPS) 대비 약 91배, Platform(3,968 TPS) 대비 1.48배다.
  - Platform S3만 Claude가 약간 느리다: TPS는 1,330.5 vs 1,326.4로 같지만 P50 225.44 vs 193.28, P95 265.66 vs 293.67. Claude 쪽은 요청당 커넥션 대여가 2번이라 200스레드 환경에서 대기열이 한 번 더 생겨 중앙값이 조금 올라간다. Virtual에서는 차이가 사라진다(대기가 캐리어를 잡지 않으므로).
- **S2는 성격이 다르다.** 처리량은 피클 원본 329.7 TPS, Claude 326.4 TPS로 둘 다 `10 ÷ 0.031초 ≈ 320 TPS` 풀 상한 그대로다. 달라진 것은 실패와 대기 위치다.
  - 피클 기준선(Virtual): 실패 143건(97.19%), P95 918.24ms, Hikari pending 최대 290.
  - Claude `DbBulkhead`: 실패 0건(100%), P50 918.52ms / P95 925.00ms / P99 935.90ms, Hikari pending 0. 대기는 세마포어 큐(`dbBulkhead.waiting` 약 290)로 옮겨갔고, 공정 FIFO라 꼬리 지연이 936ms로 오히려 더 좁고 균일하다.
  - 즉 Claude의 S2 수정은 Virtual Thread가 없앤 Tomcat 큐를 **명시적이고 관측 가능한 큐**로 되살린 것이다. "타임아웃으로 버리며 920ms를 기다리느냐, 줄 세워서 920ms를 기다리느냐"의 차이고, 처리량 자체를 늘리진 못한다. Claude도 응답에서 "큐를 늘려 해결할 문제가 아니라 쿼리·풀·캐시로 근본 해결해야 할 처리량 한계"라고 썼다. Platform에서도 같은 효과(81.21% → 100%, P50 331.91 → 909.39ms)가 났다.
- **Claude 사전 추정과 실제 측정의 차이**
  - S2 처리량 320 rps → 실측 326.4 TPS, P50/P99 0.9초 근처 → 실측 918.5 / 935.9ms로 거의 맞혔다.
  - S3 1,900 rps·P50 155ms·P99 180ms → 실측 1,975.2 TPS·150.90 / 159.26ms.
  - S4 수정 후 5,000 rps 안팎 → 실측 5,886.3 TPS.
  - 틀린 부분은 S4 수정 전 수치다. Claude는 8코어를 가정해 160 rps·P99 1.9초로 계산했지만 실제 장비는 4 vCPU라 캐리어 4개 기준 80 rps 상한 근처(64.5 TPS), P50 5.1초가 나왔다. "캐리어 수는 availableProcessors와 같다"는 전제 자체는 맞았고, 예시 코어 수를 모르는 상태에서 8을 가정한 것이다.
  - Claude가 경고한 "요청별 새 모니터 객체라 JIT escape analysis로 락이 제거될 수 있다"는 우려는 이번 측정에서는 나타나지 않았다(수정 전 Virtual 64.5 TPS, `-Djdk.tracePinnedThreads` 추적에서 `reason:MONITOR` 확인).
- **한계**: 본 실험과 같은 4 vCPU 한 장비에서 서버와 Node 부하 생성기가 CPU를 나눠 쓴다. 절대 TPS보다 상대 비교용이다. Claude 수정은 대표 1회 + 반복 1회, 피클 S3-fixed·S4-lock은 단일 대표 실행값과 비교했다.

## 5. 파일과 재현

- `claude-fix/` — Claude가 제시한 수정 파일 7개 원문
  - `application.yml`, `db/DbBulkhead.kt`(신규), `ScenarioService.kt`, `TransactionalService.kt`, `ScenarioController.kt`, `GlobalExceptionHandler.kt`, `StatsController.kt`
- `claude-results/` — Claude 수정본 측정 원본 JSON
  - `s2-virtual.json`, `s2-virtual-r2.json`, `s3-virtual.json`, `s3-virtual-r2.json`, `s4sync-virtual.json`, `s4sync-virtual-r2.json`
  - `s2-platform.json`, `s3-platform.json`, `s4sync-platform.json`
- 피클 측 원본: [`results/raw/`](../results/raw)

재현하려면 `src/main` 사본에 `claude-fix/` 파일들을 덮어쓰고(패키지 경로 유지: `db/DbBulkhead.kt` → `src/main/kotlin/com/lab/vthreads/db/DbBulkhead.kt`, `application.yml` → `src/main/resources/application.yml`), 빌드한 뒤 본 실험과 같은 스크립트·부하 생성기로 측정한다.

```
./gradlew --no-daemon build -x test

# Virtual (Claude 수정본은 별도 -fixed 경로 없이 기존 경로를 고침)
./scripts/run_suite.sh virtual s2 s3 s4sync

# Platform 참고
./scripts/run_suite.sh platform s2 s3 s4sync
```
