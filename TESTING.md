# Testing guide

## Unit and integration tests

```bash
mvn test
```

Focused examples:

```bash
mvn test -Dtest=DownstreamClientSupportTest
mvn test -Dtest=FixedRateLimiterServiceTest
mvn test -Dtest=RouterControllerTest
```

### What is covered

| Area | Notes |
|------|--------|
| `DownstreamClientSupport` | WireMock HTTP stubs with `Content-Type: application/json`; circuit breaker failure counts on HTTP errors; bulkhead vs CB metrics; `CallNotPermittedException` unwrapped from `ExecutionException` (see production fix). |
| `FixedRateLimiterService` | Per-(vendor, traffic class) limits; metrics; A vs B refill (intervally vs greedy) with one short sleep. |
| `DownstreamService`, `RoutingResponse` | Mockito orchestration and DTO mapping. |
| `RouterController` | `@WebMvcTest` + mocked `DownstreamService`; invalid JSON / bad enum → **400** via `HttpMessageNotReadableException` handler. |
| `Vendor1Client` / `Vendor2Client` | WireMock verifies JSON shape (`DownstreamARequest` / `DownstreamBRequest`) and resilience key prefix. |
| `DownstreamClientRouter`, `MockServerConfig*` | Dispatch and mockserver config API. |
| `GlobalExceptionHandler` | Standalone MockMvc + probe controller. |

## Load tests (Gatling)

```bash
mvn gatling:test
```

Prerequisites: routing service reachable at `http://localhost:8080` (and downstream MockServer as configured), matching the simulations’ `http.baseUrl`.

All four simulations assert:

- HTTP **200** on route endpoints (failures are expressed in the JSON `outcome` field, not HTTP status).
- Presence of `$.outcome` in the response body.

Coarse global assertions (p95 latency and successful request percentage) are enabled to tolerate intentional shedding.

Reports: `target/gatling/` (after a successful run).

## Interpreting load test results (execution model)

This service uses a blocking-over-async execution model. Each in-flight downstream call holds both a Tomcat request thread and a bulkhead worker thread for the full duration of the call. Under vendor slowness, this amplifies thread pressure across both pools simultaneously.

When analyzing Gatling results or Prometheus metrics, always inspect the following together:

| Signal | What it tells you |
|--------|-------------------|
| Tomcat active threads (`tomcat_threads_current_busy`) | Request-thread saturation; can spike even before bulkhead fills |
| Bulkhead active count (`resilience4j_bulkhead_active_thread_count`) | Per-vendor capacity consumption |
| Bulkhead rejected count (`resilience4j_bulkhead_rejected_calls`) | Local capacity exhaustion — not a vendor health signal |
| Vendor p95 latency (`vendor_call_latency_ms`) | Downstream slowness that increases hold time across both thread pools |
| Token denials (`token_denied_total`) | Admission-control pressure upstream of bulkhead |

**Common misinterpretation to avoid:** bulkhead rejection (`BULKHEAD_FULL`) indicates the local thread pool is exhausted, not that the vendor is unhealthy. During vendor slowdowns, bulkhead threads fill up because downstream calls take longer, not because vendor error rates are rising. Treat `BULKHEAD_FULL` and `CIRCUIT_BREAKER_OPEN` as distinct signals.

**What to expect under vendor slowdown:**

- Vendor p95 latency rises
- Bulkhead active-thread count rises toward pool max
- If hold time × request rate > pool size, bulkhead rejects begin
- Tomcat thread utilization rises in parallel, not after
- Apparent latency spikes at the endpoint level may occur independent of token limits

## MockServer dynamic configuration (limitation)

`POST /mockserver/config` updates **`MockServerConfigState` in memory only**. It does **not** push latency, error rate, or status code changes to the real MockServer process. Therefore:

- Gatling scenarios that periodically POST mockserver config **do not** change WireMock/MockServer behavior end-to-end until propagation is implemented (MockServer client/API) or a separate harness drives MockServer.
- Scenarios still validate routing-service behavior against **static** MockServer expectations loaded from `mockserver/initializer.json`.

## Commands summary

| Command | Purpose |
|---------|---------|
| `mvn test` | All JVM tests |
| `mvn gatling:test` | Load tests (requires running app) |

There is no Maven Wrapper in this repo; use a local Maven installation.
