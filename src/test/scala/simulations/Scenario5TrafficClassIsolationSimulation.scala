package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

// TimeLimiters: v1-A 120 ms  /  v1-B 300 ms.
// Latency of 250 ms: above A-timeout (250 > 120) → v1-A CB opens; below B-timeout (250 < 300) → v1-B stays CLOSED.
class Scenario5TrafficClassIsolationSimulation extends Simulation {

  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feederA = csv("feeders/scenario_5.csv").circular
  private val feederB = csv("feeders/scenario_5.csv").circular

  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 5 — Traffic Class Isolation Under Vendor Latency Degradation",
      "Goal: v1-A and v1-B CB instances are independent. 250 ms kills A (>120 ms), B survives (<300 ms)."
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
      "PHASE 1 / 3  |  0–30 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps A + 20 rps B  (both healthy)",
      "Panel  5  Circuit Breakers  → all instances CLOSED",
      "Panel  9  Emulator Config   → V1 flat 20 ms, V2 flat 30 ms  (below all timeouts: A=120 ms, B=300 ms)",
      "Panel  8  Outcome Dist.     → A-OK and B-OK, nothing else"
    ))
    .pause(30.seconds)
    .exec(http("phase2-v1-degraded")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":250,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 2 / 3  |  30–90 s  |  V1: 250 ms  (above A-timeout 120 ms — below B-timeout 300 ms)",
      "Panel  9  Emulator Config   → V1 steps to 250 ms; V2 unchanged at 30 ms",
      "Panel  5  Circuit Breakers  → v1-A flips OPEN (250 > 120 ms); v1-B stays CLOSED (250 < 300 ms)",
      "Panel  8  Outcome Dist.     → A-CIRCUIT_BREAKER_OPEN rises; B-OK continues unaffected",
      "Panel  2  Outbound RPS      → V1-A traffic drops to ~0; V1-B and V2 traffic unchanged",
      "Panel  4  Vendor Latency p95 → V1-B p95 jumps to ~250 ms; V1-A capped at ~120 ms (timeout)"
    ))
    .pause(60.seconds)
    .exec(http("phase3-v1-recovery")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 3 / 3  |  90–120 s  |  V1: 20 ms 0% err  (recovery — v1-A HALF_OPEN probes succeed)",
      "Panel  9  Emulator Config   → V1 steps back to 20 ms",
      "Panel  5  Circuit Breakers  → v1-A: HALF_OPEN → probes succeed → CLOSED",
      "Panel  2  Outbound RPS      → V1-A traffic climbs back; V1-B and V2 unchanged",
      "Panel  8  Outcome Dist.     → A-CIRCUIT_BREAKER_OPEN collapses; A-OK and B-OK both steady"
    ))

  private val loadA = scenario("class-a-load")
    .feed(feederA)
    .exec(
      http("route-a")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadB = scenario("class-b-load")
    .feed(feederB)
    .exec(
      http("route-b")
        .post("/api/route/b")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  setUp(
    loadA.inject(constantUsersPerSec(40).during(120.seconds)),
    loadB.inject(constantUsersPerSec(20).during(120.seconds)),
    phaseManager.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    .assertions(
      global.successfulRequests.percent.gt(99),
      global.responseTime.percentile4.lt(5000)
    )
}
