# Adaptive Traffic Router — Resilience Design v2

---

## 0. What is this project

The Adaptive Traffic Router is a Spring Boot demonstration service that models a realistic production pattern: a routing layer that accepts inbound REST traffic on two semantically distinct endpoints and proxies each request synchronously to one of two downstream vendors. The vendor is determined by request data and is not predictable at the router level.

The project demonstrates:

- How to enforce different resilience behaviour for latency-critical traffic (endpoint A) versus best-effort traffic (endpoint B) within a single service instance
- How to isolate vendor failures so that a degraded V1 does not affect V2 traffic, and vice versa
- How to protect the service and its vendors using layered defences: traffic shaping, bulkhead thread isolation, circuit breaking, and time-limiting
- How to observe the system's resilience behaviour in real time using Prometheus metrics and Grafana dashboards
- How to drive realistic load scenarios with Gatling simulations that inject vendor degradation (latency spikes, error rate spikes) and observe system responses

The project is not a CRUD service. It does not store data. Its sole function is to accept, classify, protect, route, and respond — demonstrating the resilience model under configurable failure conditions.

---

## 1. System overview

### 1.1 Inbound traffic

The router exposes two REST endpoints:

**POST /api/route/a — Endpoint A (latency-critical)**
- Stable projected throughput: ~500 RPS
- Hard latency budget: 200ms end-to-end
- For every request: either return a result within 200ms, or fail fast immediately
- No waiting, no queueing, no retrying

**POST /api/route/b — Endpoint B (best-effort)**
- Bursty projected throughput: 0–500 RPS
- No hard latency budget
- Can tolerate bounded waiting, but must not overload the service or vendors
- Still fail-fast when capacity is genuinely unavailable

### 1.2 Downstream vendors

Both endpoints proxy to one of two vendors determined by the request payload:

**Vendor V1**: expected sustainable throughput ~100 RPS
**Vendor V2**: expected sustainable throughput ~200 RPS

Vendors are not interchangeable. There is no failover from V1 to V2 or vice versa. There are no retries. The vendor selection is opaque to the router — it is embedded in the request.

### 1.3 The capacity problem

At peak, inbound load can reach 1000 RPS (500 A + 500 B). The combined vendor capacity is 300 RPS. At any moment, up to 700 RPS cannot be satisfied regardless of how many service instances exist. The service must therefore fail fast on excess requests before they consume internal resources, cause queuing, inflate latency, and break the 200ms A budget.

---

## 2. Architecture and code structure

### 2.1 Request path

Every request follows this exact path through the codebase. Understanding this chain is essential to understanding where each resilience mechanism sits.

```
RouterController
  → DownstreamService          (orchestration, rate limiting, outcome recording)
    → FixedRateLimiterService  (admission control — first protection layer)
    → DownstreamClientRouter   (vendor dispatch by VendorType)
      → Vendor1Client          (V1-specific payload mapping)
        or Vendor2Client       (V2-specific payload mapping)
          → DownstreamClientSupport.execute(...)
              [CircuitBreaker decorator]
              [TimeLimiter decorator]
              [ThreadPoolBulkhead submission]
              → WebClient (outbound HTTP via Reactor Netty)
```

**RouterController** (`com.example.router.api`): thin inbound layer. Accepts requests, records endpoint duration metrics, delegates to `DownstreamService`. Contains no routing or resilience logic.

**DownstreamService** (`com.example.router.service.downstream`): orchestration entry point. Calls the rate limiter first. If admitted, dispatches to the vendor client via `DownstreamClientRouter`. Records the routing outcome (`router_request_total` metric tagged with endpoint and outcome).

**FixedRateLimiterService** (`com.example.router.ratelimit`): per-(vendor, class) token bucket admission control. First line of defence. Runs before any downstream work begins.

**DownstreamClientRouter**: selects the correct vendor client for the requested VendorType.

**Vendor1Client / Vendor2Client**: vendor-specific adapters. Map the generic `RoutingRequest` to the vendor's expected payload format. Extend `DownstreamClientSupport` to inherit shared resilience execution.

**DownstreamClientSupport**: shared execution engine. Applies the Resilience4j decorator chain (CB, TimeLimiter, bulkhead) keyed by the `(vendor, trafficClass)` resilience instance name. Executes the outbound HTTP call. Classifies exceptions into `RoutingResult` outcomes.

**DownstreamMetricsRegistry**: records vendor call metrics (`vendor_call_success_total`, `vendor_call_error_total`, `vendor_call_latency_ms`).

**VendorConnectivityHealthIndicator**: on `ApplicationReadyEvent`, probes each vendor's `/actuator/health` endpoint, pre-warms the Reactor Netty connection pool, and gates the service's readiness state. The service only becomes ready (and Docker Compose healthcheck passes) after all vendor probes succeed. This eliminates cold-start TCP connection overhead during the first seconds of load.

### 2.2 Resilience instance naming

All resilience instances are keyed by `VendorType.resilienceKey(ServiceType)` which produces:

- `v1-A` — V1 calls for endpoint A traffic
- `v1-B` — V1 calls for endpoint B traffic
- `v2-A` — V2 calls for endpoint A traffic
- `v2-B` — V2 calls for endpoint B traffic

This key is used identically across `FixedRateLimiterService`, `CircuitBreakerRegistry`, `ThreadPoolBulkheadRegistry`, and `TimeLimiterRegistry`. All four protection layers are fully partitioned by (vendor, class).

### 2.3 Vendor emulators

Two standalone Spring Boot services (`vendor-emulator-v1`, `vendor-emulator-v2`) run as separate Docker containers. Each emulator:

- Accepts POST requests on `/` (the vendor API)
- Applies configurable sleep latency and error injection rate from its current `EmulatorConfig`
- Exposes a control plane at `/control/config` and `/control/reset` for Gatling phase managers to configure fault injection
- Emits its own Prometheus metrics (`emulator_request_total`, `emulator_error_injected_total`, `emulator_configured_latency_ms`, `emulator_configured_error_rate`) tagged with `vendor=V1` or `vendor=V2`

The emulators are demo infrastructure — they model real downstream vendors for load testing purposes. They are not part of the production routing logic.

### 2.4 Observability

Prometheus scrapes three targets: `adaptive-traffic-router`, `vendor-emulator-v1`, `vendor-emulator-v2`. Grafana dashboards display:

- Incoming RPS split by traffic class (A vs B)
- Incoming latency p50/p95/p99
- Outbound RPS and error rate per vendor (dual-Y)
- Vendor call latency p95 per vendor
- Circuit breaker state timeline (state-timeline panel per instance)
- Rate limiter denials per (vendor, class)
- Bulkhead active threads per instance
- Router outcome distribution (OK, RATE_LIMITED, CIRCUIT_BREAKER_OPEN, VENDOR_ERROR, VENDOR_TIMEOUT, BULKHEAD_FULL)
- Emulator configured latency and error rate (dual-Y, correlates injected conditions with system response)

---

## 3. The resilience model

### 3.1 Design choice: shared instance serving both A and B

The current implementation serves both endpoint A and endpoint B within the same JVM. This is a deliberate demo simplification. A production deployment at scale would separate A and B into distinct pod groups (see section 7 for that discussion). Within the shared instance, all A-vs-B isolation is enforced by the application-level protection mechanisms described below.

The shared design is defensible for production at moderate scale provided:
- The JVM is adequately provisioned (CPU and heap) so B traffic does not cause GC pauses that breach A's 200ms budget
- Each protection layer enforces the per-class boundary (as described below)
- The circuit breaker acts as the hard last-resort protection against vendor overload

### 3.2 Why four instances of each protection layer

Because A and B have fundamentally different timeout budgets (120ms vs 300ms) and queue semantics (zero queue vs bounded queue), they cannot share a single CB, bulkhead, or TimeLimiter instance per vendor. The (vendor, class) key space is the minimum necessary partitioning:

- Sharing a CB across A and B would require choosing one slow-call threshold. At 150ms vendor latency, one threshold would either incorrectly trip the B CB (150ms < 300ms B budget — B is fine) or fail to trip the A CB (150ms > 120ms A budget — A is timing out). Scenario 3 in the load tests demonstrates this exactly.
- Sharing a bulkhead across A and B would require one queue size. A must have zero queue (any queue wait risks breaching the 200ms budget). B benefits from a bounded queue to absorb bursts. These are contradictory requirements.
- Sharing a rate limiter across A and B allows B bursts to consume A's vendor quota, causing A requests to be denied during B overload even when A load is within the vendor's sustainable capacity.

The total number of protection instances is the same whether you use a shared or split deployment. In the shared deployment, the class boundary is enforced inside the application. In the split deployment, it is enforced at the process boundary, and each process carries simpler two-instance configuration (v1, v2 only).

---

## 4. Protection layers in detail

### 4.1 Rate limiter — traffic shaper and priority gate

**Current implementation**: `FixedRateLimiterService` using Bucket4j in-memory token buckets.

**Role in the system**

The rate limiter is the first line of defence, running before any downstream work is attempted. Its primary roles are:

1. **Priority isolation**: reserve a fixed fraction of each vendor's budget for A traffic, preventing B bursts from consuming A's vendor quota. Even if B sends 500 RPS, A retains its reserved allocation.
2. **Traffic smoothing**: cap the rate of outbound calls to each vendor to a known level, protecting the vendor from being overwhelmed by inbound bursts.
3. **Fail-fast admission**: requests denied by the rate limiter return immediately with `RATE_LIMITED` outcome — no bulkhead thread consumed, no vendor call attempted, no latency incurred beyond the token check itself.

**Current static configuration**

V1 total vendor capacity: 100 RPS. V2 total vendor capacity: 200 RPS. Each vendor's budget is split 80% to A (latency-critical, stable demand) and 20% to B (best-effort):

```
V1-A: 80 RPS    V1-B: 20 RPS    (V1 total: 100 RPS)
V2-A: 160 RPS   V2-B: 40 RPS    (V2 total: 200 RPS)
```

**Token bucket refill semantics**

A-class buckets use `refillGreedy` (continuous drip). At 80 RPS, one token is made available every 12.5ms. The bucket never empties mid-second under normal load, eliminating spurious denials at the refill boundary.

B-class buckets use `refillIntervally` (full batch per second). The entire B allocation becomes available at once each second. This suits B's burst-absorption design — a burst of B requests can consume the full second's allocation immediately and then queue in the bulkhead while waiting for the next refill.

Both A and B buckets are pre-filled to capacity at startup (`initialTokens`) to avoid cold-start denials.

**The rate limiter does not know vendor capacity**

This is an important design point. The static limits above are set based on expected incoming load and desired traffic prioritisation — not based on measured vendor capacity. The rate limiter is a traffic shaper, not a vendor capacity enforcer. The circuit breaker is the actual protection against vendor overload (see 4.3).

**Multi-pod behaviour**

The current implementation is in-memory, correct for a single-pod deployment. With multiple pods, each pod enforces its own local limit independently. Traffic is not precisely coordinated across pods. The circuit breaker provides the reactive safety net for cases where the combined pod traffic exceeds vendor capacity.

A Redis-backed distributed token bucket (Bucket4j with Redis backend) would provide precise global coordination but adds operational complexity. For this demo, in-memory is correct and sufficient. For production multi-pod deployment, distributed rate limiting becomes necessary only if precise vendor capacity enforcement is required contractually — if the CB safety net is acceptable, per-pod limits set to `vendorLimit / podCount` are a workable approximation.

### 4.2 Bulkhead — thread pool isolation

**Implementation**: Resilience4j `ThreadPoolBulkhead`, one instance per (vendor, class) key.

**Role in the system**

Vendor calls are synchronous and blocking. Each in-flight call holds a thread for the duration of the vendor response time. Without bulkheads, a slow vendor could occupy unlimited threads, starving all other work. The bulkhead gives each (vendor, class) combination a dedicated, bounded thread pool. When the pool is full:
- A-class: the request is rejected immediately (`BULKHEAD_FULL`) — no queue, no waiting
- B-class: the request enters a bounded queue; if the queue is also full, the request is rejected

**Thread sizing calculation**

Thread count is derived from the expected sustained throughput through each bulkhead and the vendor's p95 response time. Using a planning assumption of 150ms vendor p95 (conservative) and a 2x safety factor for jitter and tails:

```
threads ≈ rps × latency_seconds × safety_factor
threads ≈ rps × 0.15 × 2.0
threads ≈ rps × 0.30
```

Applying to each instance:

```
v1-A: 80 RPS × 0.30 = 24 threads, queue = 0
v2-A: 160 RPS × 0.30 = 48 threads, queue = 0
v1-B: 20 RPS × 0.30 = 6 threads, queue = 100
v2-B: 40 RPS × 0.30 = 12 threads, queue = 200
```

Total bulkhead threads: 90. Tomcat max threads is set to 200 to accommodate the thread double-spend: each in-flight request holds one Tomcat request-processing thread and one bulkhead thread simultaneously (the Tomcat thread blocks on `.get()` while the bulkhead thread executes the vendor call). The effective concurrency ceiling is `min(available Tomcat threads, sum of relevant bulkhead threads)`.

**Queue semantics**

A-class queue = 0 because any time spent waiting in a queue reduces the remaining time budget for the actual vendor call. At a 200ms end-to-end budget, a 50ms queue wait leaves only 150ms for vendor response, network, and serialisation. Queue waiting is unpredictable and causes p95/p99 latency spikes. Fail-fast is preferable to slow success for A.

B-class queue is bounded (100 for V1-B, 200 for V2-B). B can absorb short burst peaks in the queue. Queue drains as bulkhead threads complete in-flight calls. If the queue fills, additional B requests are rejected. Queue sizes are starting values to be tuned based on observed queue depth and wait time metrics.

### 4.3 Circuit breaker — reactive vendor health protection

**Implementation**: Resilience4j `CircuitBreaker`, one instance per (vendor, class) key.

**Role in the system**

The circuit breaker is the hard last-resort protection against vendor overload or degradation. It observes the outcomes of vendor calls — errors (`VendorHttpException`) and slow calls (calls approaching the TimeLimiter budget) — and opens when failure exceeds the configured threshold. While open, all requests to that (vendor, class) combination are rejected immediately with `CIRCUIT_BREAKER_OPEN`, giving the vendor complete breathing room to recover.

The rate limiter is a traffic shaper that reduces the probability of needing the CB. The CB is the mechanism that actually stops traffic when the vendor is genuinely overwhelmed. These are complementary roles, not redundant ones.

**Failure classification**

The CB records two types of failures:
- `VendorHttpException`: the vendor returned an HTTP error status (4xx/5xx). Thrown inside the Reactor Mono chain so the CB decorator captures it as a failure.
- Slow calls: calls that exceed `slowCallDurationThreshold`. These do not need to throw an exception — the CB tracks duration independently.

`TimeoutException` from the TimeLimiter is also classified as a failure in `DownstreamClientSupport.execute()`, returned as `VENDOR_TIMEOUT`. The CB records it as a failure because the vendor failed to respond within budget.

**Per-class threshold rationale**

A and B have separate CB instances because they require different slow-call thresholds:

- A slow-call threshold: 80ms (2/3 of the 120ms TimeLimiter budget). A call taking 80ms is not yet timed out but is consuming most of A's latency budget. Tracking slow calls lets the CB open before timeouts accumulate — early warning.
- B has no slow-call threshold configured. B's 300ms budget means calls up to 300ms are acceptable. The CB for B responds only to errors, not to latency.

This asymmetry is not possible with a single shared CB per vendor.

**Current configuration**

All four CB instances share these parameters:

```
slidingWindowSize: 50 calls
failureRateThreshold: 50%
waitDurationInOpenState: 10s
automaticTransitionFromOpenToHalfOpenEnabled: true
```

A-class additionally:
```
slowCallDurationThreshold: 80ms
slowCallRateThreshold: 50%
permittedNumberOfCallsInHalfOpenState: 5
```

B-class:
```
permittedNumberOfCallsInHalfOpenState: 10
```

B gets more HALF_OPEN probe calls (10 vs 5) because B's higher latency tolerance means each probe takes longer to complete, and more probes provide more confidence before fully reopening.

`automaticTransitionFromOpenToHalfOpenEnabled: true` prevents the CB from staying stuck OPEN when caller backoff reduces traffic to zero. The CB will automatically attempt probes after `waitDurationInOpenState` even with no arriving requests.

**Sliding window and detection latency**

At 40 A RPS split 50/50 across vendors, V1-A receives ~20 RPS. The 50-call window fills in ~2.5 seconds. This is the maximum detection latency — the time between the vendor starting to fail and the CB opening. During this window, A requests experience timeouts or errors. At 200ms TimeLimiter budget and 20 RPS, up to ~10 A requests may timeout before the CB opens.

This exposure window is the inherent cost of reactive protection. The adaptive rate limiter (see section 5) addresses this by reducing load before the CB needs to trip.

### 4.4 Time limiter — per-call deadline enforcement

**Implementation**: Resilience4j `TimeLimiter`, one instance per (vendor, class) key.

**Role in the system**

The TimeLimiter enforces a hard per-call deadline. If the vendor call does not complete within the configured duration, the call is cancelled and `TimeoutException` is thrown, which `DownstreamClientSupport` maps to `VENDOR_TIMEOUT`.

```
v1-A, v2-A: 120ms (leaves 80ms for inbound processing, network, response serialisation within 200ms budget)
v1-B, v2-B: 300ms (B has no hard budget; 300ms is a generous ceiling to prevent indefinite blocking)
```

The Reactor Netty response timeout is set 20ms shorter than the TimeLimiter deadline. This causes Netty to cancel the outbound TCP connection before the TimeLimiter cancels the outer `CompletionStage`, ensuring the connection is returned to the pool cleanly rather than leaked until the global connection timeout fires.

The different timeout values per class are why separate instances are required. A single shared TimeLimiter cannot have two timeout durations.

---

## 5. Adaptive rate limiting — planned evolution

### 5.1 The limitation of static rate limiting

The static rate limiter has a fundamental problem: it is configured based on assumed vendor capacity, not observed vendor capacity. The vendor's actual sustainable throughput may be higher or lower than the configured limit, and it may change over time due to vendor-side scaling, degradation, or time-of-day effects.

If the vendor can handle more than the configured limit, the router leaves capacity on the table. If the vendor can handle less, the static limit does not protect it — the CB is the only thing that saves the vendor, after it has already started failing.

### 5.2 The adaptive rate limiter concept

Instead of a static token budget, the rate limiter maintains a mutable allowed rate per (vendor, class) that adjusts continuously based on observed vendor health signals. The control loop implements Additive Increase / Multiplicative Decrease (AIMD) — the same algorithm used by TCP congestion control:

**When the vendor is healthy** (low error rate, latency well below TimeLimiter budget):
- Slowly increase the allowed rate: `rate = rate + increment`
- This probes for additional capacity. The increment is small (e.g. 1–5 RPS per second) to avoid overshooting.

**When the vendor shows early stress** (latency rising, approaching slow-call threshold, or first errors appearing):
- Sharply decrease the allowed rate: `rate = rate × decrease_factor` (e.g. multiply by 0.5–0.7)
- The decrease is aggressive to back off quickly before full degradation.

**When the rate reaches zero** (vendor is fully degraded):
- Stop all calls. Equivalent to CB OPEN, but reached gradually rather than as a binary switch.
- After a hold period, send a single probe call. If it succeeds, begin increasing from a low floor. If it fails, stay at zero and wait again.

**When the circuit breaker opens**:
- Immediately drop the adaptive rate to zero. The CB opening is an unambiguous signal that the vendor is overloaded. The adaptive limiter does not need its own failure threshold — the CB threshold is the hard stop.

**When the circuit breaker closes**:
- Begin the additive increase from a conservative floor rate rather than jumping back to the previous maximum.

### 5.3 Why this is better than the current design

**Proactive, not reactive**

The current CB reacts after the sliding window fills with failures. At 20 RPS to V1-A, this takes ~2.5 seconds. During those seconds, A requests experience timeouts. The adaptive limiter starts reducing load on the first signs of stress — rising latency, not yet errors — before timeouts accumulate.

**Proportional throttling**

The CB is binary: fully open or fully closed. The adaptive limiter can throttle to 50% of normal rate when the vendor is partially degraded, rather than stopping completely. The vendor gets reduced load proportional to its observed stress. This is more appropriate for gradual degradation (e.g. vendor CPU climbing under load) than the all-or-nothing CB response.

**Smooth recovery**

When a CB closes, traffic jumps immediately from zero to full rate, risking re-tripping the CB if the vendor has not fully recovered. The adaptive limiter ramps up from a low floor, confirming the vendor can sustain increasing load before committing to full rate.

**Automatic capacity discovery**

The additive increase phase continuously probes for available capacity. If the vendor has scaled up and can now handle 150 RPS instead of 100, the adaptive limiter discovers this automatically. No configuration change required.

**No need for Redis**

The adaptive limiter can operate without cross-pod coordination. All pods observe the same upstream reality — the vendor degrading — and react independently. When the vendor is degraded, all pods see errors and slow calls and all pods independently decrease their local rate. The aggregate rate across pods drops proportionally.

The ramp-up phase has imprecision: multiple pods increasing simultaneously can collectively overshoot. However, since the decrease is multiplicative (aggressive) and the increase is additive (slow), the system converges downward fast and upward slowly. Overshoots during ramp-up are brief and self-correcting.

### 5.4 A-from-B protection in the adaptive design

**The problem**

The static design protects A traffic from B bursts through physically separate token buckets. V1-A's 80-token bucket and V1-B's 20-token bucket are independent. No matter how many B requests arrive, they can only consume V1-B tokens. V1-A tokens are unreachable by B traffic — the protection is structural.

The naive adaptive design breaks this guarantee. Both v1-A and v1-B adaptive limiters observe the same physical vendor. If a B burst overwhelms V1:

1. V1 starts degrading — latency rising, errors appearing
2. v1-B's adaptive limiter sees the signals and begins reducing B rate — correct
3. v1-A's adaptive limiter also sees degradation on its A calls — because V1 is degrading for everyone — and also begins reducing A rate
4. A traffic is being throttled because B caused the problem

The adaptive limiter cannot distinguish "V1 is degrading because B is overloading it" from "V1 is degrading for an unrelated reason". Both v1-A and v1-B back off together. A is collateral damage from B's burst.

**The solution: vendor-level health with asymmetric priority decrease**

The feedback loop must operate at two levels simultaneously:

**Vendor-level health signal**: a single shared health score per vendor, derived from the combined observation of all calls to that vendor (both A and B). This represents "how stressed is V1 right now" independently of which class caused the stress.

**Asymmetric decrease policy**: when the vendor-level health signal indicates stress, the decrease is applied asymmetrically by priority:

1. First, reduce B rate aggressively (multiplicative decrease). B is the burst source and the lower-priority class. Shed B load until either the vendor recovers or B reaches zero.
2. Only if the vendor remains stressed after B has been reduced to near zero, begin reducing A rate.
3. During recovery (additive increase), restore A rate first, then restore B rate once A is at a healthy level.

This policy ensures that under vendor stress caused by a B burst, B traffic is shed while A traffic is preserved. The total rate sent to the vendor decreases, giving it breathing room, but the A allocation is protected until B has been fully exhausted.

**Concrete control loop structure**

Each feedback loop iteration (e.g. every 500ms) executes:

```
vendorHealth = observe(vendor)   // combined latency + error signal across A and B calls

if vendorHealth is HEALTHY:
    increase(v1-A rate, additive)
    increase(v1-B rate, additive)

if vendorHealth is STRESSED:
    decrease(v1-B rate, multiplicative)   // shed B first
    if v1-B rate is near zero and vendor still STRESSED:
        decrease(v1-A rate, multiplicative)  // only then shed A

if vendorHealth is CRITICAL or CB is OPEN:
    set(v1-B rate, 0)    // stop B immediately
    set(v1-A rate, 0)    // stop A as well — CB is the hard stop

on recovery (CB closes or vendor returns to HEALTHY):
    increase(v1-A rate, additive)   // restore A first
    when v1-A is at a healthy level:
        increase(v1-B rate, additive)  // then restore B
```

**What this preserves from the static design**

The asymmetric decrease policy reimplements the priority guarantee of the static 80/20 split — dynamically rather than statically. Instead of hardcoding "A gets 80 RPS and B gets 20 RPS", the adaptive limiter says "A gets priority over vendor capacity; B is shed first under pressure". The actual rates are discovered from vendor behaviour rather than assumed at configuration time.

**What this adds over the static design**

Under stress that is not caused by B (e.g. the vendor itself is degrading independently, or V1 latency increases for infrastructure reasons), the adaptive limiter reduces both A and B proportionally — unlike the static design which would continue sending A at 80 RPS and B at 20 RPS until the CB trips. The adaptive limiter responds before the CB needs to open.

### 5.5 Relationship between adaptive rate limiter and circuit breaker

With an adaptive rate limiter, the CB's role changes from primary protection to safety net:

**Adaptive rate limiter**: primary control loop. Reacts to early signals (latency trend, first errors). Throttles proportionally with A-priority shedding. Manages recovery with slow ramp-up. Eliminates most vendor overload before it becomes severe.

**Circuit breaker**: hard backstop. Trips if the adaptive limiter reacts too slowly, malfunctions, or the vendor degrades faster than the limiter can track. With a well-tuned adaptive limiter, the CB should rarely open. When it does open, it drives an immediate rate-to-zero in the adaptive limiter — the CB and limiter are coordinated, not competing.

**Time limiter and bulkhead**: unchanged. Individual call deadline enforcement and thread pool isolation are orthogonal to the rate control loop and remain necessary regardless.

### 5.6 Implementation plan

The adaptive rate limiter replaces `FixedRateLimiterService` with an `AdaptiveRateLimiterService` that:

1. Maintains a mutable `AtomicDouble currentRate` per (vendor, class) key, initialised to a conservative starting value
2. On each `tryConsume()` call, reconstructs or updates the Bucket4j bucket if the rate has changed since the last call
3. Runs a background feedback loop (scheduled at e.g. 500ms interval) that:
   - Reads `vendor_call_latency_ms` and `vendor_call_error_total` from `DownstreamMetricsRegistry`
   - Reads CB state from `CircuitBreakerRegistry`
   - Computes the rate adjustment: additive increase if healthy, multiplicative decrease if stressed, zero if CB is open
   - Updates `currentRate`
4. Exposes the current adaptive rate as a Prometheus gauge (`adaptive_rate_limit_current`) tagged by (vendor, class) for dashboard visibility

The CB event listener (`CircuitBreaker.EventPublisher`) drives immediate rate drops on CB state transitions, without waiting for the next feedback loop iteration.

The existing 4-instance (vendor, class) key structure, Micrometer metrics, and `application.yml` configuration remain unchanged. The adaptive limiter is a drop-in replacement for `FixedRateLimiterService` at the `DownstreamService` call site.

---

## 6. End-to-end request lifecycle

### 6.1 Endpoint A request

1. Request arrives at `RouterController.routeA()`
2. `endpoint_request_duration` timer starts
3. `DownstreamService.route(ServiceType.A, request)` called
4. `FixedRateLimiterService.tryConsume(vendor, A)` — checks V1-A or V2-A token bucket
   - No token available → return `RATE_LIMITED`, record metric, respond to caller immediately (< 1ms)
5. Token consumed → `DownstreamClientRouter.clientFor(vendor).call(request, A)`
6. `DownstreamClientSupport.execute(A, webClient, payload)`:
   - Resolve `v1-A` or `v2-A` CB, bulkhead, TimeLimiter instances
   - `CircuitBreaker.decorateCompletionStage()` wraps the call
   - `TimeLimiter.decorateCompletionStage()` applies 120ms deadline
   - `bulkhead.submit()` — acquire a thread from the v1-A or v2-A pool (queue=0, so immediate rejection if full)
   - `BULKHEAD_FULL` → return immediately
   - `CallNotPermittedException` (CB OPEN) → return `CIRCUIT_BREAKER_OPEN` immediately
   - Outbound HTTP via Reactor Netty with Netty-level 100ms response timeout
   - Vendor responds within 120ms → `recordSuccess()`, return `OK`
   - Vendor responds with error → `VendorHttpException` → `recordError()`, return `VENDOR_ERROR`
   - 120ms elapsed → `TimeoutException` → `recordError()`, return `VENDOR_TIMEOUT`
7. `recordOutcome(A, result)` — increment `router_request_total{endpoint=A, outcome=...}`
8. `RoutingResponse` returned to caller

### 6.2 Endpoint B request

Identical to A except:
- Uses `ServiceType.B` → resolves `v1-B` or `v2-B` instances
- Bulkhead has bounded queue (100 or 200): request may wait briefly if threads are busy
- TimeLimiter budget is 300ms
- CB has no slow-call threshold

---

## 7. Shared vs split deployment

### 7.1 Current implementation: shared

One deployment serves both A and B. A and B share JVM heap, GC cycles, CPU, Tomcat threads, and connection pools. All A-vs-B isolation is enforced by the four-instance protection layer configuration.

This is appropriate for the demo and defensible for production at moderate scale provided:
- The JVM is provisioned with CPU headroom so B bursts do not throttle the container
- ZGC or G1GC is used with heap sized to avoid full GC pauses exceeding 200ms
- The four-instance protection configuration is correctly maintained

The risk that cannot be fully mitigated with overprovisioning: a B-side bug (OOM, uncaught exception corrupting shared state) brings down A. A bad B deployment restart takes down A. These are process-boundary failures that no amount of in-process protection can prevent.

### 7.2 Alternative: split deployment

Group A pods expose only `/api/route/a`. Group B pods expose only `/api/route/b`. The JVM process boundary provides structural isolation.

**Additional benefits over shared**:
- B GC pauses, B memory spikes, and B CPU saturation have zero effect on A pods — guaranteed at the OS level, not the application level
- Independent deployment: B configuration changes (queue sizes, timeout policy) do not require restarting A pods
- Independent scaling: B autoscales aggressively during bursts; A scales conservatively for stability
- A pod crash does not affect B traffic and vice versa

**Cost**: two deployment configs, two CI/CD pipelines, two sets of dashboards, routing must direct A and B traffic to the correct deployment group at the load balancer level.

**Protection layer simplification in split deployment**:

Each group only handles one traffic class, so per-class partitioning is structural, not configurational. Each group needs only two instances of each protection layer (v1, v2) instead of four. The configuration per group is simpler and unambiguous — every timeout, queue size, and slow-call threshold applies uniformly to all traffic in that group.

Total instances across both groups remains the same (4 of each layer), but the configuration surface per instance is halved.

### 7.3 Decision guidance

Choose shared if:
- One team owns both A and B, deployed together
- Traffic scale is moderate and JVM overprovisioning is feasible
- Operational simplicity matters more than strict process isolation

Choose split if:
- A has a contractual latency SLA that must be isolated from any B-side disruption
- A and B are owned or deployed independently
- B traffic is large enough and bursty enough to measurably impact A p99 latency despite overprovisioning — observed in production, not assumed

---

## 8. Gatling load scenarios

The following scenarios exercise the resilience model systematically. Each scenario configures the vendor emulators to specific conditions and observes system response on the Grafana dashboard.

**Baseline for all scenarios**: 40 RPS to endpoint A, 20 RPS to endpoint B, V1 at 20ms latency, V2 at 30ms latency, 0% error rate on both.

**Scenario 1 — Happy Path**: confirm clean baseline. All traffic flows. No denials. No CB trips. A-OK and B-OK are the only outcomes.

**Scenario 2 — Rate Limit Overload**: A traffic surges to 200 RPS after a 60s baseline. V1-A (80 RPS limit) starts denying ~20 RPS of A traffic. V2-A (160 RPS limit) absorbs its ~100 RPS share without denial. B traffic (20 RPS, well within B limits) is completely unaffected. Demonstrates admission control protecting vendors from surge without CB involvement.

**Scenario 3 — Latency Degradation → CB Open → Recovery**: V1 latency raised to 150ms (above 120ms A TimeLimiter, below 300ms B TimeLimiter). v1-A CB opens (A times out), v1-B CB stays closed (B is within budget). V2 is unaffected. V1 recovers, v1-A CB closes. Demonstrates class-specific timeout isolation.

**Scenario 4 — Error Rate Spike → CB Open → Recovery**: V1 error rate raised to 70% (exceeds 50% CB failure threshold). Both v1-A and v1-B CBs open (errors are class-agnostic — they fail regardless of which class called the vendor). V2 unaffected. Recovery demonstrates HALF_OPEN probing and CB closure.

**Scenario 5 — Traffic Class Isolation**: V1 latency at 250ms. v1-A opens (250 > 120ms), v1-B stays closed (250 < 300ms). B traffic to V1 continues at 250ms latency uninterrupted. Demonstrates that CB instances are fully independent per class.

**Scenario 6 — Vendor Isolation**: V2 error rate raised to 70%. v2-A and v2-B CBs open. V1 CBs stay completely closed. V1 traffic continues normally while V2 is protected. Demonstrates that vendor CB instances are fully independent.

---

## 9. Configuration reference

### 9.1 Rate limiter
```
V1-A: 80 RPS   (80% of V1's 100 RPS capacity, reserved for A)
V1-B: 20 RPS   (20% of V1's 100 RPS capacity, reserved for B)
V2-A: 160 RPS  (80% of V2's 200 RPS capacity, reserved for A)
V2-B: 40 RPS   (20% of V2's 200 RPS capacity, reserved for B)
```

A-class: refillGreedy (continuous drip), pre-filled at startup
B-class: refillIntervally (full batch per second), pre-filled at startup

### 9.2 Bulkhead
```
v1-A: 24 threads, queue 0
v2-A: 48 threads, queue 0
v1-B: 6 threads, queue 100
v2-B: 12 threads, queue 200
Tomcat max threads: 200
```

### 9.3 Circuit breaker
```
All instances:
  slidingWindowSize: 50
  failureRateThreshold: 50%
  waitDurationInOpenState: 10s
  automaticTransitionFromOpenToHalfOpenEnabled: true

v1-A, v2-A additionally:
  slowCallDurationThreshold: 80ms
  slowCallRateThreshold: 50%
  permittedNumberOfCallsInHalfOpenState: 5

v1-B, v2-B:
  permittedNumberOfCallsInHalfOpenState: 10
```

### 9.4 Time limiter
```
v1-A, v2-A: 120ms
v1-B, v2-B: 300ms
Netty response timeout: TimeLimiter - 20ms
```

### 9.5 Recorded metrics
```
router_request_total{endpoint, outcome}          — routing outcome per class
vendor_call_success_total{vendor}                — successful vendor calls
vendor_call_error_total{vendor}                  — failed vendor calls
vendor_call_latency_ms{vendor, quantile}         — vendor call latency distribution
token_allowed_total{vendor, trafficClass}        — rate limiter admissions
token_denied_total{vendor, trafficClass}         — rate limiter denials
bulkhead_rejected_total{name}                    — bulkhead rejections
endpoint_request_duration{endpoint}              — end-to-end request duration
emulator_request_total{vendor}                   — emulator inbound RPS
emulator_error_injected_total{vendor}            — emulator injected errors
emulator_configured_latency_ms{vendor}           — current emulator latency setting
emulator_configured_error_rate{vendor}           — current emulator error rate setting
adaptive_rate_limit_current{vendor, trafficClass} — (planned) current adaptive rate
```
