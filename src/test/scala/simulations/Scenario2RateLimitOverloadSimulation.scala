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
  // Phase 3 returns to the baseline load for another 60 s so the dashboard windows can clearly
  // show shedding collapsing and normal traffic patterns re-establishing.
  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 2 — Inbound Rate Exceeds Rate Limits → Recovery",
      "Goal: Vendor-scoped token buckets enforce the configured per-vendor ceilings during overload, then visibly normalize once inbound traffic returns to baseline."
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
      "PHASE 1 / 3  |  0–60 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps A + 20 rps B  (below rate limits)",
      "Panel  1  Incoming RPS    → ~60 rps total; A ~40, B ~20",
      "Panel  6  Traffic Accounting → incoming ~= forwarded; shed = 0%",
      "Panel  3  Outbound RPS    → V1 ~30 rps, V2 ~30 rps; err% = 0 (no line shown)",
      "Panel  4  Vendor Latency  → V1 p95 ~20 ms, V2 p95 ~30 ms  (stable after window fills)",
      "Panel  8  Outcome Dist.   → A-OK and B-OK only",
      "Panel  5  Circuit Breakers → all CLOSED"
    ))
    .pause(60.seconds)
    .exec(ScenarioConsole.phase(
      "PHASE 2 / 3  |  60–120 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  500 rps A + 20 rps B  (with an even vendor split, each vendor sees ~260 rps against fixed ceilings V1=100 rps and V2=200 rps)",
      "Panel  1  Incoming RPS    → A spikes sharply to ~500 rps; B stays at ~20 rps",
      "Panel  6  Traffic Accounting → incoming ~520 rps; forwarded ~300 rps; shed ~220 rps; shed% ~42%",
      "Panel  3  Outbound RPS    → V1 outbound capped near 100 rps; V2 capped near 200 rps; err% absent",
      "Panel  4  Vendor Latency  → V1 and V2 p95 unchanged — rate-limited requests never reach vendors",
      "Panel  8  Outcome Dist.   → RATE_LIMITED spikes sharply while admitted traffic still returns OK",
      "Panel 13  Limiter Signal  → V1 and V2 token denials rise as an internal cause signal, but panel 6 is the source of truth for shed traffic",
      "Panel  5  Circuit Breakers → all remain CLOSED — CB never sees the excess load",
      "Panel  9  Emulator Config  → flat 20 ms V1, 30 ms V2 throughout"
    ))
    .pause(60.seconds)
    .exec(ScenarioConsole.phase(
      "PHASE 3 / 3  |  120–180 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps A + 20 rps B  (traffic returns to baseline)",
      "Panel  1  Incoming RPS    → A drops back to ~40 rps; B remains ~20 rps",
      "Panel  6  Traffic Accounting → forwarded converges back to incoming; shed collapses toward 0%",
      "Panel  3  Outbound RPS    → V1 and V2 settle back near ~30 rps each; err% absent",
      "Panel  4  Vendor Latency  → V1 p95 ~20 ms, V2 p95 ~30 ms again",
      "Panel  8  Outcome Dist.   → RATE_LIMITED fades out; A-OK and B-OK dominate again",
      "Panel 13  Limiter Signal  → token denials fall back toward zero as demand returns below ceilings",
      "Panel  5  Circuit Breakers → all remain CLOSED"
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
      constantUsersPerSec(500).during(60.seconds),
      constantUsersPerSec(40).during(60.seconds)
    ),
    loadScenarioB.inject(constantUsersPerSec(20).during(180.seconds)),
    phaseManager.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    // HTTP status stays 200 for domain outcomes; phase 2 intentionally drives a large RATE_LIMITED share,
    // and phase 3 gives the 1-minute dashboard windows time to normalize back to baseline.
    .assertions(
      global.successfulRequests.percent.gt(20),
      global.responseTime.percentile4.lt(1000)
    )
}
