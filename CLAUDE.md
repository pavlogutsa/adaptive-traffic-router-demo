# CLAUDE.md

## Project identity
This repository is a **Spring Boot 3.3 / Java 21 demo** for an **adaptive traffic router** with resilience controls per **(vendor, traffic class)**.

The system accepts inbound traffic on two REST endpoints:
- `POST /api/route/a` = latency-critical traffic (`ServiceType.A`)
- `POST /api/route/b` = best-effort traffic (`ServiceType.B`)

It routes requests to one of two downstream vendors:
- `VendorType.V1`
- `VendorType.V2`

This is not a CRUD service. It is a **request routing + protection demo**. Most changes should preserve these core behaviors:
- fail-fast admission before downstream work
- separate resilience behavior for A vs B traffic
- separate resilience behavior for V1 vs V2
- observable outcomes and latency metrics

---

## What matters most in this codebase

### 1) Preserve the routing model
The main request path is:
1. `RouterController`
2. `DownstreamService`
3. `FixedRateLimiterService`
4. `DownstreamClientRouter`
5. `Vendor1Client` or `Vendor2Client`
6. `DownstreamClientSupport.execute(...)`
7. outbound HTTP via `WebClient`

Do not collapse this into controller logic.
Do not bypass `DownstreamService` for new routing behavior.
Do not add vendor-specific logic to the controller.

### 2) Preserve the resilience partitioning
Resilience instances are keyed like:
- `v1-A`
- `v2-A`
- `v1-B`
- `v2-B`

These keys must stay aligned across:
- vendor clients
- `application.yml`
- circuit breaker instances
- thread-pool bulkheads
- time limiters

Any change to naming must be updated everywhere consistently.

### 3) Traffic classes have intentionally different behavior
Current intended behavior:
- **A** = latency-sensitive, tighter timeout, no queue
- **B** = burst-tolerant, looser timeout, bounded queue

When changing limits, queues, bulkheads, or timeouts, keep the semantic difference between A and B explicit.
Do not “simplify” A and B into the same configuration unless the change is deliberate and documented.

### 4) Rate limiting is admission control, not decoration
`FixedRateLimiterService` is the first protection layer.
It is currently:
- in-memory
- fixed-rate
- per `(vendor, trafficClass)`
- instrumented with allowed/denied counters

Do not move rate limiting after downstream execution.
Do not remove the per-vendor/per-class split.
If replacing it with configurable or distributed rate limiting, preserve:
- fail-fast rejection semantics
- explicit metrics
- clear mapping from policy to `(vendor, traffic class)`

---

## Key packages and responsibilities

### `com.example.router.api`
Inbound HTTP API.
- `RouterController` exposes `/api/route/a` and `/api/route/b`
- should stay thin
- should not contain resilience or vendor logic

### `com.example.router.service.downstream`
Core routing and downstream invocation layer.
- `DownstreamService` = orchestration entry point
- `DownstreamClientRouter` = vendor dispatch
- `Vendor1Client` / `Vendor2Client` = vendor-specific adapters
- `DownstreamClientSupport` = shared resilience + outbound HTTP execution
- `DownstreamMetricsRegistry` = downstream metrics bookkeeping
- `DownstreamProperties` = downstream base URLs + client settings

### `com.example.router.ratelimit`
Admission control.
- `FixedRateLimiterService` owns token-bucket logic and rate-limit metrics

### `com.example.router.mockserver`
Demo-only control plane for simulated downstream behavior.
- this is demo support code, not real production API design
- do not let mockserver assumptions leak into main routing flow

### `com.example.router.model`
Shared API/domain model.
- `RoutingRequest`
- `RoutingResponse`
- `RoutingResult`
- `ServiceType`
- `VendorType`

---

## Important current constraints and known quirks

### This repo is a demo, but changes should still be senior-level
Even though it is a demo, prefer production-grade patterns unless they would overcomplicate the purpose.

### The environment includes macOS artifact files
The repo contains `._*` Apple metadata files from archive creation.
These are noise and should not be treated as source files.
Ignore them in analysis and remove them if doing cleanup.

### There is at least one package/path mismatch
`GlobalExceptionHandler.java` is under `src/main/java/com/example/router/api/` but declares package:
- `com.example.router.api.exception`

Be careful when moving or fixing files like this. Keep package declarations and filesystem paths aligned.

### There is sensitive-looking local tooling config in `.cursor/config.json`
Treat any credentials or tokens in repo config as sensitive.
Do not duplicate them in docs, examples, commits, or generated files.
If asked to review the repo, call this out.

### Build execution may depend on local tooling
The repo uses Maven (`pom.xml`) but no Maven wrapper is present.
If adding contributor guidance, mention the wrapper gap rather than pretending builds are fully reproducible.

---

## Coding guidance for this project

### Prefer these patterns
- keep controllers thin
- keep routing orchestration in `DownstreamService`
- keep vendor-specific payload mapping in vendor clients
- keep shared resilience flow inside `DownstreamClientSupport`
- prefer immutable DTOs / records for new request/response types
- preserve Micrometer instrumentation when refactoring
- keep configuration externalized in `application.yml` / `@ConfigurationProperties`

### Avoid these patterns
- business logic in controllers
- stringly-typed vendor logic scattered across classes
- duplicating resilience code in each vendor client
- silently changing timeout / queue semantics
- removing metrics during refactors
- mixing unrelated demo behavior into main request flow

### If you add a new vendor
You will usually need to update all of these:
- `VendorType`
- `application.yml` under `router.downstream.vendors`
- new `VendorXClient`
- downstream routing registration through `DownstreamClient`
- rate limiter policy in `FixedRateLimiterService`
- resilience instances in `resilience4j.*`
- tests covering routing + resilience + error mapping

### If you add a new traffic class
You will usually need to update all of these:
- `ServiceType`
- endpoint/API behavior
- rate limiter policy
- resilience instance naming and config
- timeout expectations
- bulkhead queue/threads
- tests and metrics tags

---

## Testing guidance
This repo already contains focused unit tests around:
- rate limiting
- downstream service orchestration
- downstream client support behavior
- routing response mapping

When changing behavior, prefer targeted tests near the changed layer:
- `DownstreamServiceTest` for orchestration/routing decisions
- `FixedRateLimiterServiceTest` for admission-control behavior
- `DownstreamClientSupportTest` for timeout / circuit breaker / bulkhead / HTTP-result mapping

For new behavior, test outcomes in terms of:
- `RoutingResult`
- response body contract
- vendor selection
- timeout/error classification
- metrics side effects where important

Do not add broad integration tests when a focused unit test would prove the behavior more clearly.
If adding integration tests, make them justify real end-to-end value.

---

## Observability guidance
Metrics are part of the demo contract.
Preserve or improve them when changing code.

Current important metrics include:
- `endpoint_request_duration`
- `vendor_call_success_total`
- `vendor_call_error_total`
- `vendor_call_latency_ms`
- `token_allowed_total`
- `token_denied_total`

If changing names, tags, or registration, do it deliberately and update docs/tests accordingly.
Avoid hidden metric cardinality growth.

---

## Safe refactor rules
Before making significant changes:
1. identify which layer owns the change
2. list impacted classes
3. check whether resilience instance names still match config
4. check whether metric names/tags still match intent
5. check whether `RoutingResult` mapping changes externally visible behavior

For larger refactors, prefer:
- one mechanical cleanup change
- then one behavioral change
- then test updates

Do not mix architecture cleanup, API contract changes, and resilience-policy changes in one diff unless explicitly asked.

---

## Good task shapes for this repo
Good tasks:
- trace request flow from endpoint to downstream vendor
- review resilience-policy alignment across code and config
- add validation to inbound request DTOs without changing routing semantics
- make downstream configuration safer and more explicit
- improve error handling contract while preserving outcome mapping
- add a new vendor or traffic class with complete config/test coverage

Higher-risk tasks that require care:
- changing `DownstreamClientSupport.execute(...)`
- changing thread-pool bulkhead behavior
- changing timeout classification
- changing rate-limit policy placement
- changing metric names
- changing request/response shape for `/api/route/*`

---

## Recommended review posture
When reviewing this repo, judge it by these priorities:
1. correctness of routing and outcome mapping
2. preservation of resilience semantics
3. clarity of separation between orchestration and vendor adapters
4. observability of success/failure/latency
5. cleanliness of configuration and tests

If you propose improvements, keep them practical for a demo-sized codebase.
Do not recommend enterprise ceremony unless it directly improves correctness, resilience, or maintainability.

---

## Useful local commands
Assuming local Maven and Docker are installed:

```bash
# run support stack

docker compose up -d

# build
mvn package

# run app
mvn spring-boot:run

# run tests
mvn test

# run Gatling tests
mvn gatling:test
```

Because this repo currently has no Maven wrapper, do not assume `./mvnw` exists.
