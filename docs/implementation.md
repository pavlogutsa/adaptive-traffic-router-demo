# RoutingService Resilience Prototype — Staged Implementation Plan (Spring Boot + Gatling + Redis + Prometheus/Grafana + docker-compose)

This document is a **detailed, staged plan** to prototype and validate a resilience model for a single Spring Boot RoutingService that serves two endpoints with different latency goals, using:
- **Spring Boot (latest)**, **Java 21**
- **Two controllers**: `/A/**` (latency-critical) and `/B/**` (best-effort)
- **Vendor simulators** (V1, V2) with runtime-controllable behaviors
- **Redis** for **distributed rate limiting** and **inter-pod coordination**
- **Prometheus + Grafana** for metrics
- **Gatling** for load testing
- **Local docker-compose** for an end-to-end system

> Goal: Implement a minimal-but-faithful system that demonstrates **fail-fast**, **bulkhead isolation**, and **adaptive rate limiting driven by vendor p95**, then verify behavior with repeatable performance experiments.

---

## 0) Problem Statement & Success Criteria

### We are solving:
- Two inbound endpoints:
  - **Endpoint A**: strict latency budget **200ms** end-to-end (fail fast if not satisfiable), stable load ~**500 rps**
  - **Endpoint B**: best-effort, bursty **0–500 rps**
- Each request calls exactly one vendor (**V1** or **V2**) based on request data.
- Vendors are synchronous downstream dependencies (no retries, no failover).

### Why resilience is needed:
- Vendor performance varies; if vendor latency increases, blocked threads build up and melt down the service.
- B bursts must not degrade A latency behavior.
- We don’t know true vendor throughput limits; we must **discover max sustainable throughput** via controlled probing.

### Final success criteria:
1. **No meltdown**: bounded threads/queues; failures occur as fast token denials rather than long tail timeouts.
2. **A latency invariant**:
   - Under reasonable vendor latency: A p95 stays within budget.
   - Under vendor degradation: A fails fast (no queue buildup).
3. **Adaptive behavior**:
   - Slowly probes upward to maximize throughput.
   - Quickly backs off on p95/timeouts.
   - No rapid oscillation (“sawtooth”).
4. **Isolation**:
   - B bursts do not cause A latency spikes beyond unavoidable vendor behavior.

---

## 1) Prototype Architecture (Minimum Faithful Setup)

### Components (docker-compose)
1. **routing-service** (single Spring Boot app)
   - Two controllers:
     - **Controller A**: `/A/route` (latency-critical)
     - **Controller B**: `/B/route` (best-effort)
   - Both proxy to vendors (V1 or V2) synchronously using `RestClient` (or `WebClient` in blocking mode if desired).
   - **Distributed rate limiter** (Bucket4j + Redis) per vendor+endpoint-class:
     - `V1-A`, `V2-A`, `V1-B`, `V2-B`
   - **Bulkheads** per vendor (Resilience4j ThreadPoolBulkhead):
     - Separate pools for V1 and V2
     - Controller A configured fail-fast (no queue)
     - Controller B optionally bounded queue (small, bounded)
   - Strict timeouts:
     - A vendor call timeout chosen to preserve 200ms budget
     - B vendor call timeout slightly larger (still bounded)
   - Emits metrics:
     - vendor call latency histograms
     - token denials
     - bulkhead rejections
     - adaptive p95 estimate (from Redis histogram)
     - current `target_rps` per bucket

2. **vendor-sim-v1** and **vendor-sim-v2** (simple Spring Boot or lightweight server)
   - `/call` endpoint: responds with controllable delay/error modes
   - `/control` endpoint: update runtime behavior (latency profile, blackhole, error rate, optional load-based slowdown)

3. **redis**
   - Stores:
     - distributed token buckets (Bucket4j)
     - histogram time-slice keys
     - adaptive controller shared state (`target_rps`, cooldown, best/last_good)

4. **prometheus**
   - Scrapes RoutingService + vendor sims

5. **grafana**
   - Dashboards for validation

6. **gatling** (run on host)
   - Scenarios for:
     - A stable 500 rps
     - B burst 0→500 rps
   - Experiments controlling VendorSim via `/control` during test phases

> NOTE: Even though earlier we discussed split deployments A/B, this prototype uses **one app with two controllers**. We still validate isolation by making A and B use separate logical limiter keys and separate request paths (and optionally separate bulkhead configs). Later, if desired, you can run two docker replicas of RoutingService with routing rules.

---

## 2) Repository Layout (Suggested)

routing-resilience-prototype/
routing-service/
src/main/java/... (controllers, vendor client, resilience, metrics)
src/test/java/... (unit tests)
build.gradle or pom.xml
vendor-sim/
vendor-sim-v1/
vendor-sim-v2/
gatling/
src/test/scala/... (scenarios + experiments)
docker-compose.yml
prometheus/
prometheus.yml
grafana/
provisioning/ (datasources, dashboards)
dashboards/
scripts/
control-vendors.sh
run-gatling.sh


---

## 3) Core Design Choices (Readable Explanation)

### 3.1 Rate limiter (what it is and why)
A **rate limiter** is a gate that only allows a certain number of vendor calls per second.
If the service cannot get a token, it returns **no data immediately** (fail fast) instead of queueing and timing out.

We use rate limiting to:
- protect vendors from overload
- protect our service from internal backlog
- enforce predictable failure behavior

### 3.2 Adaptive rate limiting (what it means)
Instead of a fixed cap, the limiter continuously:
- starts from a conservative rate
- **probes upward** to find maximum sustainable throughput
- **backs off quickly** when vendor p95 latency/timeouts worsen
- **recovers slowly** when the vendor stabilizes

### 3.3 Bulkheads (what they are and why)
A **bulkhead** limits concurrency per vendor so one vendor cannot consume all threads.
Even with rate limiting, if vendor latency spikes, threads can fill. Bulkheads contain that.

---

## 4) Staged Implementation Plan

### Stage 0 — Setup & Tooling (1–2 hours)
**Goal:** repo boots, builds, runs with compose.

**Tasks**
- Create RoutingService project:
  - Spring Boot latest, Java 21
  - Dependencies:
    - spring-boot-starter-web
    - spring-boot-starter-actuator
    - micrometer-registry-prometheus
    - resilience4j-spring-boot3
    - bucket4j-core + bucket4j-redis (or bucket4j-redis-jedis/lettuce)
    - redis client (Lettuce recommended)
- Create VendorSim V1/V2 projects:
  - same Boot baseline (or single project parameterized by env var)
- Add docker-compose with:
  - routing-service, vendor-sim-v1, vendor-sim-v2, redis, prometheus, grafana
- Add Prometheus scrape config and minimal Grafana provisioning.

**Deliverables**
- `GET /actuator/prometheus` returns metrics
- `POST /A/route` and `/B/route` proxy to vendor sims

---

### Stage 1 — Baseline Resilience (Fixed Limits, No Adaptation)
**Goal:** prove plumbing: global distributed rate limits + bulkheads + fail-fast.

#### 1.1 RoutingService endpoints
- **Controller A**: `POST /A/route`
  - request includes `vendor: "V1"|"V2"`
  - strict deadline behavior: fail fast if no token or bulkhead reject
- **Controller B**: `POST /B/route`
  - same request format, best-effort

#### 1.2 Vendor client (synchronous)
- Use `RestClient` with timeouts:
  - A vendor timeout e.g. **120–150ms** (budget left for routing overhead)
  - B vendor timeout e.g. **300–500ms** (still bounded)

#### 1.3 Distributed rate limiting (fixed)
- Implement Bucket4j + Redis distributed bucket per key:
  - `rl:bucket:V1:A`, `rl:bucket:V2:A`, `rl:bucket:V1:B`, `rl:bucket:V2:B`
- Set fixed refill rates for now (conservative starter values):
  - V1-A: 20 rps, V2-A: 40 rps
  - V1-B: 5 rps,  V2-B: 10 rps
- On deny → fail fast (return “no data”).

#### 1.4 Bulkheads (fixed)
- Resilience4j `ThreadPoolBulkhead` per vendor:
  - V1 bulkhead: `core=8 max=8` (initial)
  - V2 bulkhead: `core=16 max=16` (initial)
- **Controller A**: queue=0 (direct handoff fail fast)
- **Controller B**: optional small queue (e.g., 25–50) OR queue=0 initially and add later
- No retries.

#### 1.5 Metrics instrumentation
Add counters/histograms:
- `vendor_call_latency_ms{vendor}`
- `vendor_timeouts_total{vendor}`
- `token_denied_total{vendor,group}`
- `bulkhead_rejected_total{vendor,group}`
- endpoint latency histograms:
  - `endpoint_latency_ms{endpoint="A|B"}`

#### 1.6 Stage 1 tests (Gatling)
- Test A-only: stable 500 rps for 2–3 minutes, vendors stable latency 30–50ms
  - Expect: A latency stable; many token denials if fixed caps are low
- Test overload: raise A to 1000 rps
  - Expect: more token denials, but no queue meltdown; latency should not blow up.

**Pass Criteria**
- A p95 remains within budget under reasonable vendor behavior until denials dominate.
- Under overload, failures are fast denials (not timeouts).
- Bulkhead rejects show up under concurrency stress instead of tail blowups.

---

### Stage 2 — Fleet Histogram in Redis (p95 without Prometheus reads)
**Goal:** compute rolling p95 per vendor+group from Redis with low overhead.

#### 2.1 Local batching collector
In RoutingService:
- For each vendor call:
  - record latency in ms
  - record timeout
- Update an **in-memory 1-second accumulator**:
  - histogram bucket counters
  - total count
  - timeouts count
- Every 1s flush deltas to Redis:
  - Keys: `vh:{vendor}:{group}:hist:{slot}`, `...:count:{slot}`, `...:timeouts:{slot}`
  - slot = `epochSeconds / 10` (10-second slots)
  - TTL = 180 seconds

#### 2.2 Redis Lua script: compute rolling p95
- Input: vendor+group, current slot
- Summation: last 6 slots (60s)
- Output:
  - `p95_ms`
  - `sample_count`
  - `timeout_rate`
- Expose this as:
  - `GET /internal/state` returns computed values and current fixed limiter values
  - metric gauge: `vendor_p95_estimate_ms{vendor,group}`

#### 2.3 Stage 2 tests
- Compare:
  - Redis p95 estimate vs Prometheus histogram p95 for vendor call latency
- Validate Redis cost:
  - redis ops/sec remains reasonable (flush once/sec per container)

**Pass Criteria**
- Redis p95 tracks vendor behavior changes within ~60–90 seconds.
- Redis overhead is small and stable.
- Computed p95 and Prometheus p95 are directionally aligned.

---

### Stage 3 — Adaptive Controller (Probe/Backoff Capacity Discovery)
**Goal:** discover max sustainable throughput without assuming vendor caps.

#### 3.1 Shared adaptive state in Redis
For each vendor+group:
- `vh:{vendor}:{group}:state` hash with:
  - `target_rps`
  - `best_rps`
  - `last_good_rps`
  - `cooldown_until_ms`
  - `mode` (PROBE_UP | RECOVER | HOLD)
  - `last_update_ms`
  - `version`

Initialize states at startup if missing:
- V1-A: target=20; V2-A: target=40; V1-B: 5; V2-B: 10

#### 3.2 Atomic update logic (no leader)
Every ~10 seconds ± jitter, each pod:
1. Reads p95/timeouts/sample via Lua (Stage 2)
2. Reads current state
3. Computes proposed new target_rps via deterministic rules
4. Calls Redis Lua `try_update_state()`:
   - enforces:
     - min samples guard
     - cooldown
     - “one update per interval”
     - decreases win over increases
     - clamp to floor and guardrail max

#### 3.3 Controller rules (recommended defaults)
- Windows: 60s
- Min samples: 200 calls/60s per bucket to allow increases
- Thresholds (initial; tune later):
  - `p95_ok_ms`: 120
  - `p95_high_ms`: 160
  - `p95_severe_ms`: 220
  - `timeout_ok`: 0.2%
  - `timeout_high`: 1%
  - `timeout_severe`: 3%
- Decrease:
  - moderate: `*0.8`
  - severe: `*0.6`
  - cooldown after decrease: 90s
- Increase (probe):
  - every 30s of sustained health:
    - V1-A +2 rps, V2-A +4 rps
    - V1-B +1 rps, V2-B +2 rps
- Floors:
  - A floors optional (e.g., V1-A min 5, V2-A min 10)
  - B min 0
- Guardrail max (safety, not vendor cap):
  - high enough not to block discovery, low enough to prevent runaway (start e.g., 500 rps per bucket)

#### 3.4 Apply adaptive rate to limiter
- The Bucket4j distributed bucket refill rate becomes the current `target_rps`.
- Implementation strategy for prototype:
  - reconfigure buckets every 10s from state (safe for prototype)
  - OR store `target_rps` separately and use a local token gate (less ideal)
- Keep it simple: a `RateLimiterRegistry` that refreshes bucket configs on a schedule.

#### 3.5 Stage 3 tests
- **Experiment A: Squeeze max**
  - Vendor stable initially → observe `target_rps` climb
  - Vendor has a “capacity cliff” mode (optional) to create a knee
- **Experiment B: Sudden degradation**
  - At minute 3, vendor increases p95 5× or enters timeout mode
  - Observe quick backoff and increased denials
- **Experiment C: Recovery**
  - Restore vendor latency
  - Observe slow, stable probing upward without oscillation

**Pass Criteria**
- `target_rps` increases stepwise under stable vendor latency.
- Backoff triggers quickly on p95/timeouts.
- System stabilizes near sustainable throughput (no rapid sawtooth).

---

### Stage 4 — A vs B Isolation Validation (Single App, Two Classes)
**Goal:** prove A behavior holds when B is bursty and vendors fluctuate.

#### 4.1 Load profile
- A: 500 rps constant
- B: bursts 0 → 500 rps every 30s
- Then inject vendor degradation during B bursts via VendorSim `/control`.

#### 4.2 Validate isolation behavior
Even in one app, you validate logical isolation by:
- separate limiter keys (V1-A vs V1-B etc.)
- separate latency budgets/timeouts
- separate bulkhead rejection policies (A fail-fast/no queue; B optional queue)

**Pass Criteria**
- A p95 does not spike due to B bursts (except when vendor itself degrades).
- B sees more denials/backoff while A remains within its envelope.

---

## 5) VendorSim Design (Deterministic, Controllable)

### Endpoints
- `POST /call`
  - sleeps or fails based on current config
- `POST /control`
  - updates config live:
    - baseline latency range (e.g., 30–50ms)
    - tail probability + tail latency (e.g., 1% at 300ms)
    - timeout/blackhole mode (hang until client timeout)
    - error rate (e.g., 5xx at 10%)
    - optional “slowdown under load”: if rps > X, add delay or timeouts

### Implementation details
- Use an atomic config object updated by /control.
- For load-based slowdown:
  - maintain a sliding counter of requests per second
  - when above threshold, add extra delay proportionally

---

## 6) Gatling Performance Tests (Detailed Matrix)

### Common setup
- Two feeders:
  - A requests: vendor selection distribution (configurable)
  - B requests: vendor selection distribution (configurable)
- Separate scenarios for A and B so they can run concurrently.

### Experiments

#### Experiment A — “Squeeze max”
- Vendor: baseline low latency
- Adaptive controller on
- A steady 500 rps, B steady 100 rps
- Expect:
  - `target_rps` climbs
  - p95 stable until knee
  - then backoff and stabilization

#### Experiment B — “Vendor sudden degradation”
- At T=180s, call `/control` to raise latency 5× or enable timeouts
- Expect:
  - quick multiplicative decrease
  - token denials rise
  - A remains fail-fast (no long tail)

#### Experiment C — “Recovery without oscillation”
- After 2–3 minutes degraded, restore baseline latency
- Expect:
  - cooldown then slow additive increase
  - no repeated overshoot sawtooth

#### Experiment D — “B bursts do not affect A”
- A: constant 500 rps
- B: 0→500 bursts every 30s
- Vendors stable, then degraded during burst
- Expect:
  - A latency stable
  - B absorbs denials/backoff

#### Experiment E — (Optional later) Scaling realism
- Run multiple routing-service replicas in compose (scale=2..4)
- Confirm distributed limiter remains coherent
- Confirm Redis p95 is still stable and state updates remain coherent

---

## 7) Metrics & Dashboards (Must-Have)

### Per (vendor, group)
- `target_rps` (gauge) — from Redis state
- `vendor_p95_estimate_ms` (gauge) — Redis computed
- `token_denied_total` (counter)
- `vendor_call_latency_ms` (histogram)
- `vendor_timeouts_total` (counter)
- `bulkhead_rejected_total` (counter)
- `inflight_vendor_calls` (gauge, if easy)

### Per endpoint
- `endpoint_latency_ms{endpoint="A|B"}` (histogram)
- `no_data_total{endpoint="A|B"}` (counter)
- `success_total{endpoint="A|B"}` (counter)

### Grafana dashboards
1. **A/B Latency dashboard**
   - endpoint p95
   - “no data” rates
2. **Vendor health**
   - vendor call p95 (Prometheus)
   - vendor p95 estimate (Redis)
   - timeouts
3. **Limiter behavior**
   - target_rps over time
   - token denials rate
4. **Bulkheads**
   - thread utilization
   - reject counts

---

## 8) Acceptance Checklist (Per Stage)

### Stage 1
- [ ] Token denials appear under overload
- [ ] No queue meltdown / no rising timeouts from internal backlog
- [ ] Bulkhead rejects occur as expected
- [ ] A respects strict timeouts

### Stage 2
- [ ] Redis computed p95 tracks vendor changes
- [ ] Prometheus p95 and Redis p95 align directionally
- [ ] Redis overhead acceptable

### Stage 3
- [ ] target_rps increases under stability
- [ ] target_rps decreases quickly on distress
- [ ] cooldown prevents oscillation
- [ ] stable convergence near sustainable throughput

### Stage 4
- [ ] B bursts do not cause A latency spikes
- [ ] Under vendor degradation, A fails fast; B sheds more load

---

## 9) Implementation Notes & Practical Defaults

### Suggested timeouts
- A: vendor timeout ~120–150ms (leave time for app overhead)
- B: vendor timeout ~300ms (still bounded)

### Suggested bulkheads (initial)
- V1 threads: 8, queue 0 for A; queue 25 for B (optional)
- V2 threads: 16, queue 0 for A; queue 50 for B (optional)

### Redis control loop jitter
- Evaluate every ~10s with ±2s jitter to avoid synchronized updates.

### Anti-oscillation
- Use hysteresis thresholds: OK < HIGH < SEVERE
- Cooldown after any decrease
- Require N consecutive healthy windows before increasing

---

## 10) Deliverables Summary

By the end of Stage 4 you will have:
- A single RoutingService with two endpoints demonstrating:
  - fail-fast semantics
  - vendor bulkheads
  - distributed token bucket limiting
  - Redis-based fleet p95 estimation
  - coherent adaptive rate discovery (probe/backoff)
- VendorSim that can reproduce controlled downstream failure modes
- Gatling suite that produces repeatable proof graphs
- Grafana dashboards demonstrating:
  - stability under burst
  - A protection
  - adaptive behavior correctness