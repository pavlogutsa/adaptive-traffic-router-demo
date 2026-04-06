package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

class Scenario2RateLimitOverloadSimulation extends Simulation {

  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feeder = csv("feeders/scenario_2.csv").circular

  // The emulator stays healthy throughout — the bottleneck is the router's admission control.
  // Phase 1 runs for 60 s so the 1-minute Prometheus rate window fills completely before the surge,
  // giving a clean baseline on all panels (latency p95, rate-limiter, outcome distribution).
  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 2 — Inbound Rate Exceeds Rate Limits",
      "Goal: Token bucket enforces the 80 rps ceiling on V1-A and V2-A regardless of inbound surge."
    ))
    .exec(http("reset-v1").post("http://localhost:8081/control/reset").asJson)
    .exec(http("reset-v2").post("http://localhost:8082/control/reset").asJson)
    .exec(http("set-v1-healthy")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(http("set-v2-healthy")
      .post("http://localhost:8082/control/config")
      .body(StringBody("""{"latencyMs":30,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 1 / 2  |  0–60 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps A + 20 rps B  (below rate limits)",
      "Panel  1  Incoming RPS    → ~60 rps total; A ~40, B ~20",
      "Panel  6  Rate Limiter    → allowed tokens only, denied = 0",
      "Panel  3  Outbound RPS    → V1 ~30 rps, V2 ~30 rps; err% = 0 (no line shown)",
      "Panel  4  Vendor Latency  → V1 p95 ~20 ms, V2 p95 ~30 ms  (stable after window fills)",
      "Panel  8  Outcome Dist.   → A-OK and B-OK only",
      "Panel  5  Circuit Breakers → all CLOSED"
    ))
    .pause(60.seconds)
    .exec(ScenarioConsole.phase(
      "PHASE 2 / 2  |  60–120 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  200 rps A + 20 rps B  (A at 2.5x the 80 rps V1-A limit — V1-A denies ~20 rps; V2-A has 160 rps headroom)",
      "Panel  1  Incoming RPS    → A spikes sharply to ~200 rps; B stays at ~20 rps",
      "Panel  6  Rate Limiter    → V1-A denied climbs to ~20 rps; V2-A = 0 (100 rps received, 160 rps limit); B = 0",
      "Panel  3  Outbound RPS    → V1 outbound capped at 80 rps; V2 passes all ~100 rps; err% absent",
      "Panel  4  Vendor Latency  → V1 and V2 p95 unchanged — rate-limited requests never reach vendors",
      "Panel  8  Outcome Dist.   → A-RATE_LIMITED spikes; B-OK unchanged — B isolated from A surge",
      "Panel  5  Circuit Breakers → all remain CLOSED — CB never sees the excess load",
      "Panel  9  Emulator Config  → flat 20 ms V1, 30 ms V2 throughout"
    ))

  private val loadScenarioA = scenario("rate-limit-overload-a")
    .feed(feeder)
    .exec(
      http("route-a")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadScenarioB = scenario("rate-limit-overload-b")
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
    loadScenarioA.inject(
      constantUsersPerSec(40).during(60.seconds),
      constantUsersPerSec(200).during(60.seconds)
    ),
    loadScenarioB.inject(constantUsersPerSec(20).during(120.seconds)),
    phaseManager.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    // ~60 % overall success expected: phase 1 (60 s) passes fully, phase 2 A is ~75 % denied; B always passes.
    .assertions(
      global.successfulRequests.percent.gt(20),
      global.responseTime.percentile4.lt(1000)
    )
}
