# spring-virtual-thread-lab

Java 21 + Spring Boot 3.5 + Kotlin + HikariCP 환경에서 **Platform Threads**(`spring.threads.virtual.enabled=false`)와 **Virtual Threads**(`true`)를 같은 부하로 비교한 부하 테스트 랩이다. 4가지 시나리오(S1~S4)로 Virtual Threads의 정상 케이스와 대표적인 함정(커넥션 풀 병목, 트랜잭션 안 외부 호출, `synchronized` 핀닝)을 실제 서버 기동 + HTTP 부하 테스트로 측정했다.

- 실험 글 초안: 별도 아티팩트 `tistory-draft.md`
- 전체 측정 원본과 상세 해석: [`results/results.md`](results/results.md), [`results/raw/`](results/raw)

## 실험 환경

| 항목 | 값 |
| --- | --- |
| 장비 | Linux x86_64, 4 vCPU (AMD EPYC 9R14), RAM 4GB |
| JDK | Eclipse Temurin 21.0.13.1+2 |
| 스택 | Spring Boot 3.5.16, Kotlin 2.2.21, Tomcat 10.1.55, H2 2.3.232, HikariCP 6.3.3 |
| HikariCP | `maximum-pool-size=10`, `minimum-idle=10`, `connection-timeout=1000ms` |
| Tomcat | `server.tomcat.threads.max=200` (Spring Boot 기본값) |
| 부하 | Node.js v24.11.0, HTTP/1.1 keep-alive, 동시성 300, 워밍업 5초 + 측정 15초 |

지연 시뮬레이션은 코드로 실제 동작한다.

- **S1** `GET /api/s1/io` — DB 없음, 외부 API 100ms 지연을 `Thread.sleep(100)`으로 모사
- **S2** `GET /api/s2/db` — HikariCP에서 커넥션을 빌린 뒤 H2 `CALL SLEEP(30)` + `SELECT` (쿼리 30ms)
- **S3** `GET /api/s3/tx-http` — `@Transactional` 안에서 DB 읽기 → 150ms 외부 호출(`Thread.sleep(150)`) → INSERT
- **S3-fixed** `GET /api/s3/tx-http-fixed` — 150ms 외부 호출을 트랜잭션 밖으로 이동
- **S4 sync** `GET /api/s4/sync` — 요청별 모니터 객체에 `synchronized` + `Thread.sleep(50)`
- **S4 lock** `GET /api/s4/lock` — 요청별 `ReentrantLock` + `Thread.sleep(50)`
- `GET /api/stats` — HikariPoolMXBean(active/idle/pending)과 시나리오별 카운터를 JSON으로 반환

## 실측 결과

동시성 300, 워밍업 5초, 측정 15초 (S4 sync × Virtual만 워밍업 8초, 측정 60초).

| 시나리오 | 모드 | 성공 / 실패 | 성공률 | TPS | P50 (ms) | P95 (ms) | P99 (ms) | Hikari max active | Hikari max pending |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **S1** 외부 I/O 100ms | Platform | 29,890 / 0 | 100% | 1,992.7 | 150.68 | 192.84 | 195.90 | 0 | 0 |
| **S1** 외부 I/O 100ms | Virtual | 44,540 / 0 | 100% | 2,969.3 | 100.58 | 103.51 | 106.46 | 0 | 0 |
| **S2** DB 30ms, 풀=10 | Platform | 4,984 / 1,153 | 81.21% | 332.3 | 331.91 | 1,272.94 | 1,300.07 | 10 | 190 |
| **S2** DB 30ms, 풀=10 | Virtual | 4,946 / 143 | 97.19% | 329.7 | 912.24 | 918.24 | 919.30 | 10 | 290 |
| **S3** 트랜잭션 안 외부 150ms | Platform | 979 / 2,500 | 28.14% | 65.3 | 809.36 | 1,824.91 | 1,944.05 | 10 | 190 |
| **S3** 트랜잭션 안 외부 150ms | Virtual | 1,000 / 3,458 | 22.43% | 66.7 | 1,083.82 | 1,150.05 | 1,157.24 | 10 | 290 |
| **S3-fixed** 외부 호출 분리 | Platform | 19,896 / 0 | 100% | 1,326.4 | 193.28 | 293.67 | 300.62 | 1 | 0 |
| **S3-fixed** 외부 호출 분리 | Virtual | 29,774 / 0 | 100% | 1,984.9 | 150.65 | 155.11 | 161.62 | 1 | 0 |
| **S4 sync** `synchronized` 50ms | Platform | 59,530 / 0 | 100% | 3,968.7 | 75.48 | 94.92 | 97.58 | 0 | 0 |
| **S4 sync** `synchronized` 50ms | Virtual | 3,868 / 0 | 100% | 64.5 | 5,076.16 | 5,126.66 | 5,144.50 | 0 | 0 |
| **S4 lock** `ReentrantLock` 50ms | Platform | 59,520 / 0 | 100% | 3,968.0 | 75.03 | 94.51 | 97.58 | 0 | 0 |
| **S4 lock** `ReentrantLock` 50ms | Virtual | 87,963 / 0 | 100% | 5,864.2 | 50.39 | 53.55 | 68.95 | 0 | 0 |

**보조 실험 — S1 동시성 1,000 (워밍업 3초, 측정 10초)**

| 시나리오 | 모드 | 성공 / 실패 | TPS | P50 (ms) | P95 (ms) | P99 (ms) |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| S1 동시성 1,000 | Platform | 19,824 / 0 | 1,982.4 | 502.45 | 511.95 | 521.11 |
| S1 동시성 1,000 | Virtual | 87,194 / 0 | 8,719.4 | 104.61 | 161.63 | 211.92 |

### 핵심 포인트

1. **S1(정상 케이스)**: 동시 300에서 1.49배(1,992.7 → 2,969.3 TPS). Tomcat 기본 200스레드가 이미 300요청 중 200개를 처리했기 때문이고, 동시성을 1,000으로 올리면 4.4배(1,982.4 → 8,719.4 TPS)로 벌어진다.
2. **S2(풀 병목)**: 이론 용량 10 ÷ 0.03초 = 333건/초. Platform 332.3 TPS, Virtual 329.7 TPS로 처리량은 그대로다. Virtual은 Tomcat 큐가 없어져 타임아웃은 줄지만(실패 1,153 → 143건) Hikari 대기열은 290개까지 쌓이고 P95는 918ms에 달한다.
3. **S3(트랜잭션 안 외부 호출)**: Platform 65.3 TPS(성공률 28.14%), Virtual 66.7 TPS(성공률 22.43%)로 풀 크기에 갇혔다. Virtual이 오히려 성공률이 낮다. 외부 호출을 트랜잭션 밖으로 빼면 Virtual 1,984.9 TPS(성공률 100%)로 29.8배 개선되고 Hikari pending은 0이 된다.
4. **S4(`synchronized` 핀닝)**: Virtual + `synchronized`는 64.5 TPS, P50 5,076ms로 Platform(3,968.7 TPS, P50 75.48ms) 대비 61.5배 느려진다. `ReentrantLock`으로 바꾸면 Virtual 5,864.2 TPS(Platform보다 1.48배 빠름)로 회복한다.

`-Djdk.tracePinnedThreads=short`로 확인한 핀닝 추적:

```
VirtualThread[#44,tomcat-handler-4]/runnable@ForkJoinPool-1-worker-1 reason:MONITOR
    com.lab.vthreads.ScenarioController.s4Sync(ScenarioController.kt:62) <== monitors:1
```

### 피클 vs Claude(Opus 5.5) 비교 요약

같은 랩·같은 부하(동시 300, 워밍업 5초 → 측정 15초, Virtual Threads)에서 Claude(Opus 5.5)가 1회 응답으로 제시한 수정 코드를 적용해 피클의 수정안과 나란히 측정했다. 상세 방법·해석·한계와 Claude 수정 파일·원본 JSON은 [`claude-comparison/`](claude-comparison)에 있다(기준선 `src/` 코드는 그대로 유지).

| 시나리오 | 수정 | 성공 / 실패 | 성공률 | TPS | P50 (ms) | P95 (ms) | P99 (ms) |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| **S2** DB 30ms, 풀=10 | 피클 기준선(수정 없음) | 4,946 / 143 | 97.19% | 329.7 | 912.24 | 918.24 | 919.30 |
| **S2** | Claude `DbBulkhead` | 4,896 / 0 | **100%** | 326.4 | 918.52 | 925.00 | 935.90 |
| **S3** 트랜잭션 안 외부 150ms | 피클 S3-fixed(외부 호출 분리) | 29,774 / 0 | 100% | 1,984.9 | 150.65 | 155.11 | 161.62 |
| **S3** | Claude `TransactionTemplate` 분리 | 29,628 / 0 | 100% | 1,975.2 | 150.90 | 154.82 | 159.26 |
| **S4** `synchronized` 50ms | 피클 S4-lock(`ReentrantLock`) | 87,963 / 0 | 100% | 5,864.2 | 50.39 | 53.55 | 68.95 |
| **S4** | Claude `ReentrantLock.withLock` | 88,295 / 0 | 100% | 5,886.3 | 50.45 | 53.50 | 58.97 |

- **S3·S4는 사실상 동점**(차이 0.5% 이내)이다. S3는 외부 호출 150ms 천장, S4는 약 5,900 TPS로 수렴한다.
- **S2는 처리량이 아니라 실패와 대기 위치가 달라졌다.** Claude는 풀 앞에 공정 세마포어 `DbBulkhead`를 두어 실패 0건·Hikari pending 0으로 만들었지만(대기는 `dbBulkhead.waiting` 약 290으로 이동), 처리량은 풀 상한 약 320 TPS 그대로다.
- 파일: [`claude-comparison/README.md`](claude-comparison/README.md) · [`claude-fix/`](claude-comparison/claude-fix) (Claude 수정 파일 7개) · [`claude-results/`](claude-comparison/claude-results) (측정 원본 JSON)

## 저장소 구조

```
build.gradle.kts, settings.gradle.kts, gradle/          Gradle 8.14.3 래퍼 (Kotlin 2.2.21, Spring Boot 3.5.16)
src/main/kotlin/com/lab/vthreads/
  ScenarioController.kt                                S1~S4 HTTP 엔드포인트
  ScenarioService.kt                                   비트랜잭션 작업 (S1, S2, 외부 호출 모사)
  TransactionalService.kt                              @Transactional 바깥 호출 포함/분리 버전 (S3)
  StatsController.kt, LabMetrics.kt, GlobalExceptionHandler.kt
  db/SleepFunction.kt                                  H2 CALL SLEEP(ms) 별칭 함수
src/main/resources/application.yml, schema.sql         H2 스키마·시드 1,000건, Hikari 설정
loadtest/loadtest.mjs                                  Node.js closed-loop HTTP 부하 생성기
scripts/run_suite.sh                                   서버 기동 → 시나리오 부하 → 종료 자동화
results/raw/*.json                                     시나리오별 원본 측정값
results/results.md                                     상세 해석·한계·재현 방법
results/environment.txt, results/pinned-trace-excerpt.txt
claude-comparison/
  README.md                                            피클 vs Claude(Opus 5.5) 비교 방법·실측표·해석·한계
  claude-fix/                                          Claude가 제시한 수정 파일 7개 원문
  claude-results/                                      Claude 수정본 측정 원본 JSON
```

## 실행 방법

필요 도구: JDK 21, Node.js 20+ (또는 그 이상).

```
./gradlew --no-daemon build -x test

# Platform: 6개 시나리오 (서버 기동 -> 워밍업 5초 -> 측정 15초 -> 종료)
./scripts/run_suite.sh platform s1 s2 s3 s3fixed s4sync s4lock

# Virtual
./scripts/run_suite.sh virtual s1 s2 s3 s3fixed s4lock
WARMUP=8 DURATION=60 ./scripts/run_suite.sh virtual s4sync

# 보조 실험: S1 동시성 1,000
CONCURRENCY=1000 WARMUP=3 DURATION=10 SUFFIX=-c1000 ./scripts/run_suite.sh platform s1
CONCURRENCY=1000 WARMUP=3 DURATION=10 SUFFIX=-c1000 ./scripts/run_suite.sh virtual s1
```

`JAVA`, `NODE` 환경변수로 실행 파일 경로를 바꿀 수 있다(기본값 `java`, `node`). 개별 측정은 직접 실행할 수도 있다.

```
java -Xms256m -Xmx512m -jar build/libs/virtual-threads-hikaricp-lab-0.1.0.jar \
  --spring.threads.virtual.enabled=true

node loadtest/loadtest.mjs --url http://127.0.0.1:8080/api/s1/io \
  --concurrency 300 --warmup 5 --duration 15 --out results/raw/s1-virtual.json
```

핀닝 추적 확인:

```
java -Xms256m -Xmx512m -Djdk.tracePinnedThreads=short \
  -jar build/libs/virtual-threads-hikaricp-lab-0.1.0.jar \
  --spring.threads.virtual.enabled=true > results/logs/server-virtual-pinned-trace.log 2>&1 &
curl "http://127.0.0.1:8080/api/s4/sync"
grep -A1 "reason:MONITOR" results/logs/server-virtual-pinned-trace.log
```

## 측정 지표 정의와 한계

- **TPS** = 측정 창 안에서 시작된 요청 중 성공한 건수 ÷ 창 길이(초). 창 종료 시 진행 중이던 꼬리 요청까지 포함한다. 창 안 완료 기준 값은 원본 JSON의 `windowCompletedThroughputRps`에 있다.
- **P50/P95/P99** = 측정 창 안에서 완료된 성공 응답의 지연(ms, 선형 보간).
- **Hikari pending** = `GET /api/stats`에서 약 200ms마다 샘플링한 `threadsAwaitingConnection` 최댓값.
- 부하 생성기와 서버가 4 vCPU 한 장비의 CPU를 나눠 쓰므로 절대 TPS보다 Platform 대비 Virtual의 상대 변화·병목 위치를 보는 용도다.
- 외부 HTTP 호출(S1 100ms, S3 150ms)은 별도 외부 서버 없이 `Thread.sleep`으로 지연을 모사했다.
- S2/S3의 Platform은 타임아웃 재시도 역학으로 실행마다 성공률·P50 편차가 있다(상세 내용은 `results/results.md`).

## 라이선스

MIT
