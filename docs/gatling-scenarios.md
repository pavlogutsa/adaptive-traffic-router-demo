# Gatling Scenarios

This note reviews the current Gatling simulations and describes what each scenario demonstrates.

## Scenario-by-Scenario Review

### `ScenarioConsole.scala`

What it does:
- Shared helper for scenario banners and phase-by-phase dashboard guidance.
- Makes the curated scenarios readable while they are running.

### `Scenario1HappyPathSimulation.scala`

What it does:
- Baseline healthy run.
- Both vendors are healthy.
- Both traffic classes flow normally.
- Gives the expected "all green" dashboard reference.

Why it matters:
- Every failure or overload scenario needs a clean baseline for comparison.
- Helps validate that dashboard panels, routing outcomes, and normal throughput are sane before fault injection.

### `Scenario2RateLimitOverloadSimulation.scala`

What it does:
- Healthy downstream vendors.
- Overload is created at the router admission layer, not in the vendors.
- Demonstrates early shedding through `RATE_LIMITED` while downstream latency and breaker state stay healthy.

Why it matters:
- This is the canonical overload / admission-control scenario.
- It aligns directly with the traffic-accounting and overload-attribution dashboard panels.

### `Scenario3LatencyDegradationSimulation.scala`

What it does:
- Injects latency on `V1` above the shared timeout budget.
- Shows timeout pressure, circuit-breaker opening, and later recovery.
- Demonstrates a latency-driven dependency failure path.

Why it matters:
- This is the canonical latency-failure scenario.
- It is distinct from error-rate failures because the trigger is timeout / slow-call behavior rather than HTTP errors.

### `Scenario4ErrorRateSpikeSimulation.scala`

What it does:
- Injects a high error rate on `V1`.
- Shows vendor errors rising, then the circuit breaker opening, then later recovery.
- Demonstrates an error-driven dependency failure path.

Why it matters:
- This is the canonical error-rate failure scenario.
- It complements Scenario 3 rather than duplicating it, because the breaker opens for a different reason.

### `Scenario5VendorIsolationSimulation.scala`

What it does:
- Degrades `V2` while keeping `V1` healthy.
- Shows that `V2` traffic trips `v2` protection, while `V1` traffic remains steady.
- Demonstrates that the real resilience boundary is vendor.

Why it matters:
- This is the cleanest proof of vendor isolation.
- It complements Scenario 4: one scenario shows the error-driven breaker lifecycle, the other proves the failure stays contained to the affected vendor.