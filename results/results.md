# Virtual Threads vs Platform Threads + HikariCP 부하 실험 결과

실험 일시: 2026-12-20 (Asia/Seoul)
실험 코드: 이 저장소 루트 (`spring-virtual-thread-lab`)
원본 측정 데이터: `results/raw/*.json`
서버 로그: `results/logs/` (로컬 실행 시 생성, `.gitignore`로 저장소에서는 제외)

> 참고: 이 머신의 Java 런처는 경로에 한글·이모지가 들어간 `gradle-wrapper.jar`를 읽지 못해(`IllegalArgumentException: Error decoding percent encoded characters`) 빌드·실행이 실패했다. 그래서 프로젝트를 ASCII 경로에서 빌드·실행했다. 일반적인 경로에서는 그대로 `./gradlew`를 실행하면 된다.

## 1. 환경과 방법

| 항목 | 값 |
| --- | --- |
| 장비 | Linux x86_64 컨테이너, 4 vCPU (AMD EPYC 9R14), RAM 4GB |
| JDK | Eclipse Temurin 21.0.13.1+2 (OpenJDK 21.0.13.1 LTS) |
| 프레임워크 | Spring Boot 3.5.16 / Spring Framework 6.2.19 / 내장 Tomcat 10.1.55 |
| 언어 | Kotlin 2.2.21 (JVM target 21), Gradle 8.14.3 |
| DB | H2 2.3.232 인메모리 (`jdbc:h2:mem:lab`) |
| 커넥션 풀 | HikariCP 6.3.3, `maximum-pool-size=10`, `minimum-idle=10`, `connection-timeout=1000ms` |
| Tomcat | `server.tomcat.threads.max=200` (Spring Boot 기본값, Platform Threads에만 적용) |
| 서버 JVM | `-Xms256m -Xmx512m`, Platform: `--spring.threads.virtual.enabled=false` / Virtual: `true` |
| 부하 생성기 | Node.js v24.11.0, HTTP/1.1 keep-alive, closed-loop, 동시성 300 |
| 측정 조건 | 워밍업 5초 → 측정 15초 (S4 synchronized × Virtual만 워밍업 8초 → 측정 60초, 아래 설명) |

**시나리오별 지연 시뮬레이션 방식 (지어낸 수치 아님, 코드로 실제 동작)**

- **S1** `GET /api/s1/io?delayMs=100` (기본 100ms): DB 미사용. 외부 API 호출 지연은 `Thread.sleep(100)`으로 모사했다. Virtual Thread에서도 `Thread.sleep`은 캐리어를 붙잡지 않고 언마운트된다.
- **S2** `GET /api/s2/db`: HikariCP에서 커넥션을 빌린 상태로 H2 별칭 함수 `CALL SLEEP(30)` + `SELECT balance FROM accounts WHERE id=?` 실행. 쿼리 지연 30ms는 H2 안에서 실제로 30ms 대기하는 방식이다.
- **S3** `GET /api/s3/tx-http`: `@Transactional`(DataSourceTransactionManager) 안에서 DB 읽기 → 150ms 외부 HTTP 호출(동일 스레드 `Thread.sleep(150)`으로 지연만 모사) → `tx_log` INSERT. 트랜잭션 시작 시 커넥션을 잡고 커밋까지 쥐고 있다.
- **S3-fixed** `GET /api/s3/tx-http-fixed`: 150ms 외부 호출을 트랜잭션 **밖**에서 먼저 하고, 짧은 DB 트랜잭션만 실행.
- **S4 sync** `GET /api/s4/sync`: 요청마다 새 모니터 객체를 만들고 `synchronized(monitor) { Thread.sleep(50) }`. 락 경합은 없고, 오직 핀닝 여부만 본다.
- **S4 lock** `GET /api/s4/lock`: 요청마다 새 `ReentrantLock`을 잡고 `Thread.sleep(50)`.
- 보조 실험: S1만 동시성 1,000으로 추가 측정 (워밍업 3초, 측정 10초).

**지표 정의**

- **P50/P95/P99**: 측정 창 안에서 완료된 **성공 응답**의 요청~응답 완료까지 지연(ms, 선형 보간). 실패 응답 지연은 표에서 제외.
- **TPS**: 측정 창 안에서 **시작된** 요청 중 성공한 건수 ÷ 측정 창 길이(초). closed-loop 특성상 창 종료 시점에 진행 중이던 꼬리 요청(드레인)까지 포함했다. 창 안에서 완료된 건수만 세는 보수적 값은 원본 JSON의 `windowCompletedThroughputRps`에 함께 있다(예: S4 sync Virtual은 59.5 TPS).
- **성공/실패**: 클라이언트가 받은 HTTP 상태 기준. 실패는 전부 `503 POOL_TIMEOUT`(Hikari `Connection is not available, request timed out after 1000ms`, Spring 예외 `CannotGetJdbcConnectionException` / `CannotCreateTransactionException`)이었다.
- **Hikari active / pending**: `GET /api/stats`에서 약 200ms마다 `HikariPoolMXBean`의 `activeConnections` / `threadsAwaitingConnection`을 샘플링한 값의 최댓값. 부하가 걸리면 stats 요청 자체가 늦어져 샘플 수가 줄 수 있다(원본 JSON `server.sampleCount`).

## 2. S1~S4 핵심 실측 결과

동시성 300, 워밍업 5초, 측정 15초 (S4 sync Virtual만 60초).

| 시나리오 | 스레드 모드 | 성공/실패 | 성공률 | TPS | P50 (ms) | P95 (ms) | P99 (ms) | Hikari max active | Hikari max pending |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **S1** 외부 I/O 100ms, DB 없음 | Platform | 29,890 / 0 | 100% | 1,992.7 | 150.68 | 192.84 | 195.90 | 0 | 0 |
| **S1** | Virtual | 44,540 / 0 | 100% | 2,969.3 | 100.58 | 103.51 | 106.46 | 0 | 0 |
| **S2** DB 30ms, 풀=10 | Platform | 4,984 / 1,153 | 81.21% | 332.3 | 331.91 | 1,272.94 | 1,300.07 | 10 | 190 |
| **S2** | Virtual | 4,946 / 143 | 97.19% | 329.7 | 912.24 | 918.24 | 919.30 | 10 | 290 |
| **S3** `@Transactional` 안 외부 150ms, 풀=10 | Platform | 979 / 2,500 | 28.14% | 65.3 | 809.36 | 1,824.91 | 1,944.05 | 10 | 190 |
| **S3** | Virtual | 1,000 / 3,458 | 22.43% | 66.7 | 1,083.82 | 1,150.05 | 1,157.24 | 10 | 290 |
| **S3-fixed** 외부 호출을 트랜잭션 밖으로 | Platform | 19,896 / 0 | 100% | 1,326.4 | 193.28 | 293.67 | 300.62 | 1 | 0 |
| **S3-fixed** | Virtual | 29,774 / 0 | 100% | 1,984.9 | 150.65 | 155.11 | 161.62 | 1 | 0 |
| **S4 sync** `synchronized` + sleep 50ms | Platform | 59,530 / 0 | 100% | 3,968.7 | 75.48 | 94.92 | 97.58 | 0 | 0 |
| **S4 sync** (측정 60초) | Virtual | 3,868 / 0 | 100% | 64.5 | 5,076.16 | 5,126.66 | 5,144.50 | 0 | 0 |
| **S4 lock** `ReentrantLock` + sleep 50ms | Platform | 59,520 / 0 | 100% | 3,968.0 | 75.03 | 94.51 | 97.58 | 0 | 0 |
| **S4 lock** | Virtual | 87,963 / 0 | 100% | 5,864.2 | 50.39 | 53.55 | 68.95 | 0 | 0 |

### 보조 실험: S1 동시성 1,000 (워밍업 3초, 측정 10초)

| 시나리오 | 모드 | 성공/실패 | TPS | P50 (ms) | P95 (ms) | P99 (ms) |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| S1 외부 I/O 100ms, 동시 1,000 | Platform | 19,824 / 0 | 1,982.4 | 502.45 | 511.95 | 521.11 |
| S1 외부 I/O 100ms, 동시 1,000 | Virtual | 87,194 / 0 | 8,719.4 | 104.61 | 161.63 | 211.92 |

## 3. 시나리오별 해석 (실측 근거)

### S1 — Virtual Threads가 이긴 유일한(?) 정상 케이스, 그런데 배수는 생각보다 작다
- 동시 300에서 Platform 1,992.7 TPS → Virtual 2,969.3 TPS (**1.49배**), P95 192.84ms → 103.51ms.
- Platform이 1,992 TPS에서 막힌 이유는 명확하다. Tomcat 기본 `max-threads=200` × (100ms당 1건) = 초당 200건이 상한이다. 300개 요청 중 100개가 Tomcat 스레드 큐에서 기다려 P50이 150ms가 됐다.
- 동시성을 1,000으로 올리면 격차는 **4.4배**(1,982.4 vs 8,719.4 TPS)로 벌어진다. Virtual은 1,000개 요청을 100ms 대기에 걸어두고도 P50 104.61ms를 유지했다.
- 즉 "동시 300"에서는 Tomcat 기본 풀만으로도 꽤 많은 요청을 소화하기 때문에 Virtual 효과가 1.5배로 보인다. 부하 규모에 따라 체감 배수가 크게 달라진다는 점이 첫 번째 의외 포인트.

### S2 — Virtual Threads를 켜도 풀 병목은 그대로다
- 이론상 풀 용량 = 10 커넥션 ÷ 0.030초 = **333.3건/초**. 실측 Platform 332.3 TPS, Virtual 329.7 TPS로 둘 다 이천장에 붙었다. Virtual이 처리량을 늘려주지 못했다.
- 대신 차이는 **타임아웃과 대기 지연**에서 갈렸다.
  - Platform: 성공률 81.21%, 실패 1,153건(전부 `POOL_TIMEOUT`), P95 1,272.94ms. Tomcat 큐에서 기다린 뒤 Hikari 대기(최대 1,000ms)까지 겹쳐 전체 지연이 1.3초까지 늘어졌다.
  - Virtual: 성공률 97.19%, 실패 143건, P95 918.24ms. Tomcat 큐가 없어져 300개가 곧바로 Hikari 대기에 줄을 선다(`max pending=290`). 지연은 920ms 근처로 균일하지만, 1초 타임아웃에 걸리는 요청이 여전히 발생한다.
- 풀 크기가 10인데 동시 요청이 300이면 Virtual Threads 300개가 커넥션 하나를 기다리며 290개씩 쌓인다. 커넥션 대기도 "대기"라서 풀 크기가 곧 시스템 상한이라는 사실은 그대로다.

### S3 — 트랜잭션 안 외부 호출: Virtual Threads가 오히려 성공률이 낮아졌다
- Platform: 성공 979 / 실패 2,500 (성공률 28.14%), **65.3 TPS**.
- Virtual: 성공 1,000 / 실패 3,458 (성공률 22.43%), **66.7 TPS**.
- 이론상 처리량 = 10 커넥션 ÷ (150ms 외부 호출 + DB 작업) ≈ 64~66건/초. 실측이 정확히 그 값이다. Virtual이든 Platform이든 커넥션을 쥔 채 150ms를 보내니 처리량은 풀 크기에 갇힌다.
- 오히려 Virtual은 Tomcat의 200스레드 완충 장치가 없어 300개 요청이 한꺼번에 트랜잭션에 진입, Hikari 대기열이 290개까지 차고(P95 1,150.05ms) 성공률이 Platform보다 낮아졌다. "Virtual Threads를 켜면 더 빨라진다"는 가정이 가장 크게 깨지는 지점.
- **S3-fixed** (외부 호출을 트랜잭션 밖으로 이동): Platform 1,326.4 TPS(성공률 100%), Virtual 1,984.9 TPS(성공률 100%). Virtual 기준 **29.8배**(66.7 → 1,984.9 TPS) 개선됐고, Hikari를 쥐는 시간이 짧아져 `max active=1`, `pending=0`으로 풀 병목이 사라졌다. 고친 것은 Virtual Threads가 아니라 **트랜잭션 경계**였다.

### S4 — Java 21 `synchronized` 핀닝: 처리량이 61.5분의 1로 붕괴
- Platform `synchronized`: 3,968.7 TPS, P50 75.48ms → Virtual `synchronized`: **64.5 TPS**, P50 **5,076.16ms**. 처리량이 3,968.7 ÷ 64.5 = **61.5배** 줄었다.
- 같은 코드에서 `ReentrantLock`으로 바꾸면 Virtual은 **5,864.2 TPS**, P50 50.39ms로 회복한다. Platform(3,968.0 TPS)보다도 1.48배 빠르다(200스레드 상한이 없어져서).
- 원인 확인: Virtual 서버를 `-Djdk.tracePinnedThreads=short`로 띄우고 `/api/s4/sync`에 요청을 보내자 다음 추적이 로그에 찍혔다 (`results/pinned-trace-excerpt.txt`, 전체 로그 `results/logs/server-virtual-pinned-trace.log`):

```
VirtualThread[#44,tomcat-handler-4]/runnable@ForkJoinPool-1-worker-1 reason:MONITOR
    com.lab.vthreads.ScenarioController.s4Sync(ScenarioController.kt:62) <== monitors:1
```

- 같은 실행에서 `/api/s4/lock`, `/api/s1/io` 요청에서는 핀닝 추적이 찍히지 않았다(로그 전체에서 `reason:MONITOR` 1건).
- 4 vCPU 기준 캐리어 스레드 4개가 `synchronized` 블록 안 50ms 대기마다 묶여 이론 상한은 4 ÷ 0.05 = 80건/초. 실측 64.5 TPS(60초 창, 창 안 완료 기준 59.5 TPS)는 이 상한 근처에서 스케줄링·왕복 오버헤드가 더해진 값이다.
- 별도 단독 JVM 마이크로벤치(같은 300개 Virtual Thread, 50ms `sleep`)에서도 `synchronized` 79.2~79.7건/초 vs `ReentrantLock` 5,084.7~5,769.2건/초로 같은 경향을 재확인했다.

## 4. 측정 편차와 한계 (솔직히 남기는 것)

- 모든 측정은 **한 대의 4 vCPU 장비에서 서버와 Node 부하 생성기가 CPU를 나눠 쓰는 상태**로 진행했다. 절대 TPS보다 Platform 대비 Virtual의 상대 변화와 병목 위치를 보는 용도다.
- S2/S3의 Platform은 closed-loop 타임아웃 재시도 역학 때문에 실행마다 성공률·P50 편차가 있었다. 반복 실행에서 S2 Platform은 성공률 81~83%, TPS 306~332 사이였고, Virtual은 성공률 97% 내외, TPS 307~330이었다. 표에는 마지막 대표 실행값을 적었고 원본 JSON 12개를 모두 보관했다.
- S4 sync Virtual은 300개 요청이 파도처럼 동시에 몰려 P50이 약 5.1초로 나타났다. 15초 측정에서는 창 경계 효과가 커서 60초(워밍업 8초)로 다시 측정했다. 창 안 완료 기준 59.5 TPS, 시작 기준 64.5 TPS 모두 원본 JSON에 있다.
- 외부 HTTP 호출(S1 100ms, S3 150ms)은 실제 외부 서버 대신 `Thread.sleep`으로 지연을 모사했다. Virtual Thread에서 blocking I/O와 동일하게 스레드를 언마운트/핀닝하는 형태를 확인하는 데 목적이 있다.
- `-Djdk.tracePinnedThreads=short`는 이 실행에서 핀닝 추적을 1건만 출력했다(JDK 21.0.13.1 동작). 핀닝 발생 사실과 위치(`s4Sync`, `reason:MONITOR`, `monitors:1`)는 확인됐고, 성능 측정은 추적 플래그를 끈 상태에서 진행했다.

## 5. 재현 방법

```
cd spring-virtual-thread-lab
export JAVA_HOME=/path/to/jdk-21
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew --no-daemon build -x test

# Platform 6개 시나리오 (서버 기동 → 워밍업 5s → 측정 15s → 종료)
./scripts/run_suite.sh platform s1 s2 s3 s3fixed s4sync s4lock
# Virtual (s4sync는 60초 창 권장)
./scripts/run_suite.sh virtual s1 s2 s3 s3fixed s4lock
WARMUP=8 DURATION=60 ./scripts/run_suite.sh virtual s4sync
# 보조: S1 동시성 1,000
CONCURRENCY=1000 WARMUP=3 DURATION=10 SUFFIX=-c1000 ./scripts/run_suite.sh platform s1
CONCURRENCY=1000 WARMUP=3 DURATION=10 SUFFIX=-c1000 ./scripts/run_suite.sh virtual s1

# 핀닝 추적 확인
java -Xms256m -Xmx512m -Djdk.tracePinnedThreads=short -jar build/libs/virtual-threads-hikaricp-lab-0.1.0.jar \
  --spring.threads.virtual.enabled=true > results/logs/server-virtual-pinned-trace.log 2>&1 &
# (다른 셸에서) s4/sync 요청 후 로그에서 reason:MONITOR 확인
```

## 6. 원본 파일 목록

- `results/raw/s1-platform.json`, `s1-virtual.json`, `s1-platform-c1000.json`, `s1-virtual-c1000.json`
- `results/raw/s2-platform.json`, `s2-virtual.json`
- `results/raw/s3-platform.json`, `s3-virtual.json`, `s3fixed-platform.json`, `s3fixed-virtual.json`
- `results/raw/s4sync-platform.json`, `s4sync-virtual.json`, `s4lock-platform.json`, `s4lock-virtual.json`
- `results/logs/server-platform.log`, `server-virtual.log`, `server-virtual-pinned-trace.log`
- `results/logs/suite-platform.log`, `suite-virtual.log`, `suite-virtual-s4sync-60s.log`, `suite-platform-s1-c1000.log`, `suite-virtual-s1-c1000.log`
- `results/pinned-trace-excerpt.txt`
- `results/environment.txt`

참고: `results/logs/`의 서버·실행 로그는 로컬 실행 산출물이며 `.gitignore`로 저장소에서 제외한다. 저장소에는 원본 측정 JSON과 요약·환경·핀닝 추적 발췌만 올라간다.
