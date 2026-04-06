package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

// CB config for v1-A: slowCallDurationThreshold=80ms, slowCallRateThreshold=50%,
// waitDurationInOpenState=10s, automaticTransitionFromOpenToHalfOpenEnabled=true,
// permittedNumberOfCallsInHalfOpenState=5.  TimeLimiter: v1-A=120ms, v1-B=300ms.
// At 150ms: A times out (150 > 120ms) → v1-A CB opens. B survives (150 < 300ms) → v1-B stays CLOSED.
class Scenario3LatencyDegradationSimulation extends Simulation {

  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feeder = csv("feeders/scenario_3.csv").circular

  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 3 — Latency Degradation → Circuit Breaker Opens → Recovery",
      "Goal: Show full CB lifecycle driven by latency exceeding the 120 ms TimeLimiter on v1-A."
    ))
    .exec(http("reset-v1").post("http://localhost:8081/control/reset").asJson)
    .exec(http("reset-v2").post("http://localhost:8082/control/reset").asJson)
    .exec(http("phase1-v1-healthy")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(http("phase1-v2-healthy")
      .post("http://localhost:8082/control/config")
      .body(StringBody("""{"latencyMs":30,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 1 / 3  |  0–30 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps A + 20 rps B  (healthy baseline)",
      "Panel  9  Emulator Config      → V1 flat 20 ms, V2 flat 30 ms",
      "Panel  4  Vendor Latency p95   → V1 ~20 ms, V2 ~30 ms  (well under TimeLimiters)",
      "Panel  5  Circuit Breakers     → all instances CLOSED",
      "Panel  2  Outbound RPS/Vendor  → V1 and V2 each ~30 rps",
      "Panel  8  Outcome Dist.        → A-OK and B-OK only"
    ))
    .pause(30.seconds)
    .exec(http("phase2-v1-degraded")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":150,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 2 / 3  |  30–60 s  |  V1: 150 ms  (above A-timeout 120 ms — below B-timeout 300 ms)",
      "Panel  9  Emulator Config      → V1 steps up to 150 ms; V2 unchanged at 30 ms",
      "Panel  4  Vendor Latency p95   → V1 p95 spikes before CB opens (timer fires at ~120 ms)",
      "Panel  5  Circuit Breakers     → v1-A flips OPEN within ~1 s; v1-B stays CLOSED (150 < 300 ms)",
      "Panel  2  Outbound RPS/Vendor  → V1-A outbound drops; V1-B and V2 traffic unchanged",
      "Panel  8  Outcome Dist.        → A-CIRCUIT_BREAKER_OPEN rises; B-OK continues unaffected"
    ))
    .pause(30.seconds)
    .exec(http("phase3-v1-recovery")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 3 / 3  |  60–120 s  |  V1: 20 ms 0% err  (recovery — next HALF_OPEN probes will succeed)",
      "Panel  9  Emulator Config      → V1 steps back down to 20 ms",
      "Panel  5  Circuit Breakers     → v1-A: HALF_OPEN → 5 probes succeed → CLOSED",
      "Panel  4  Vendor Latency p95   → V1 p95 drops back to ~20 ms after CB closes",
      "Panel  2  Outbound RPS/Vendor  → V1 traffic climbs back; V2 unchanged",
      "Panel  8  Outcome Dist.        → A-CIRCUIT_BREAKER_OPEN collapses; A-OK and B-OK both steady"
    ))

  private val loadScenarioA = scenario("latency-degradation-a")
    .feed(feeder)
    .exec(
      http("route-a")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadScenarioB = scenario("latency-degradation-b")
    .feed(feeder)
    .exec(
      http("route-b")
        .post("/api/route/b")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  setUp(
    loadScenarioA.inject(constantUsersPerSec(40).during(120.seconds)),
    loadScenarioB.inject(constantUsersPerSec(20).during(120.seconds)),
    phaseManager.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    .assertions(
      global.successfulRequests.percent.gt(99),
      global.responseTime.percentile4.lt(5000)
    )
}
