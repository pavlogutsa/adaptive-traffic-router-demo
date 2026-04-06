package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

// CB config for v2-A and v2-B: failureRateThreshold=50%, slidingWindowSize=50,
// waitDurationInOpenState=10s, automaticTransitionFromOpenToHalfOpenEnabled=true,
// permittedNumberOfCallsInHalfOpenState=5 (A) / 10 (B).
class Scenario6VendorIsolationSimulation extends Simulation {

  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feederV1 = csv("feeders/scenario_6a.csv").circular
  private val feederV2 = csv("feeders/scenario_6b.csv").circular

  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 6 — Vendor Isolation: V2 Fails, V1 Stays Healthy",
      "Goal: v1-A/v1-B and v2-A/v2-B CB instances are independent. V2 degradation does not affect V1 traffic."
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
      "PHASE 1 / 3  |  0–30 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps A + 20 rps B each vendor  (both healthy)",
      "Panel  5  Circuit Breakers    → all instances CLOSED",
      "Panel  2  Outbound RPS/Vendor → V1 ~30 rps, V2 ~30 rps",
      "Panel  9  Emulator Config     → V1 20 ms, V2 30 ms, 0% error both",
      "Panel  8  Outcome Dist.       → A-OK and B-OK only"
    ))
    .pause(30.seconds)
    .exec(http("phase2-v2-degraded")
      .post("http://localhost:8082/control/config")
      .body(StringBody("""{"latencyMs":30,"errorRate":0.7,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 2 / 3  |  30–90 s  |  V1: healthy, V2: 30 ms 70% err  (v2-A and v2-B CBs open; v1 is unaffected)",
      "Panel  9  Emulator Config     → V2 steps to 70% error rate; V1 unchanged at 0%",
      "Panel  5  Circuit Breakers    → v2-A and v2-B flip OPEN within ~1 s; v1-A and v1-B stay CLOSED",
      "Panel  2  Outbound RPS/Vendor → V2 outbound drops to ~0; V1 outbound flat",
      "Panel  3  Error % per Vendor  → V2 briefly ~70% then drops when CB open; V1 = 0%",
      "Panel  8  Outcome Dist.       → CB_OPEN outcomes appear for V2 traffic; V1 A-OK and B-OK steady"
    ))
    .pause(60.seconds)
    .exec(http("phase3-v2-recovery")
      .post("http://localhost:8082/control/config")
      .body(StringBody("""{"latencyMs":30,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 3 / 3  |  90–120 s  |  V1: healthy, V2: 30 ms 0% err  (recovery — v2 HALF_OPEN probes succeed)",
      "Panel  9  Emulator Config     → V2 steps back to 0% error rate",
      "Panel  5  Circuit Breakers    → v2-A and v2-B: HALF_OPEN → probes succeed → CLOSED",
      "Panel  2  Outbound RPS/Vendor → V2 traffic climbs back; V1 unchanged",
      "Panel  8  Outcome Dist.       → CB_OPEN outcomes collapse; all four A-OK and B-OK"
    ))

  private val loadV1A = scenario("v1-load-a")
    .feed(feederV1)
    .exec(
      http("route-a-v1")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadV1B = scenario("v1-load-b")
    .feed(feederV1)
    .exec(
      http("route-b-v1")
        .post("/api/route/b")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadV2A = scenario("v2-load-a")
    .feed(feederV2)
    .exec(
      http("route-a-v2")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadV2B = scenario("v2-load-b")
    .feed(feederV2)
    .exec(
      http("route-b-v2")
        .post("/api/route/b")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  setUp(
    loadV1A.inject(constantUsersPerSec(40).during(120.seconds)),
    loadV1B.inject(constantUsersPerSec(10).during(120.seconds)),
    loadV2A.inject(constantUsersPerSec(40).during(120.seconds)),
    loadV2B.inject(constantUsersPerSec(10).during(120.seconds)),
    phaseManager.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    .assertions(
      global.successfulRequests.percent.gt(99),
      global.responseTime.percentile4.lt(2000)
    )
}
