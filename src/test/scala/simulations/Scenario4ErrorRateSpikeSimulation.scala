package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

// CB config for v1-A and v1-B: failureRateThreshold=50%, slidingWindowSize=50,
// waitDurationInOpenState=10s, automaticTransitionFromOpenToHalfOpenEnabled=true,
// permittedNumberOfCallsInHalfOpenState=5 (A) / 10 (B).
class Scenario4ErrorRateSpikeSimulation extends Simulation {

  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feeder = csv("feeders/scenario_4.csv").circular

  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 4 — Error Rate Spike → Circuit Breaker Opens → Recovery",
      "Goal: Show full CB lifecycle driven by 70% error injection exceeding the 50% failure threshold."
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
      "Panel  9  Emulator Config        → V1 0%, V2 0% error rate",
      "Panel  3  Outbound RPS + Error % → 0% error both vendors",
      "Panel  5  Circuit Breakers       → all instances CLOSED",
      "Panel  8  Outcome Dist.          → A-OK and B-OK only"
    ))
    .pause(30.seconds)
    .exec(http("phase2-v1-degraded")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.7,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 2 / 3  |  30–60 s  |  V1: 20 ms 70% err  (exceeds 50% failure threshold — CB opens in ~1 s)",
      "Panel  9  Emulator Config        → V1 steps to 70% error rate; V2 unchanged at 0%",
      "Panel  3  Outbound RPS + Error % → V1 error % briefly ~70% then drops (CB protecting); V2 = 0%",
      "Panel  5  Circuit Breakers       → v1-A and v1-B flip OPEN; v2-A and v2-B stay CLOSED",
      "Panel  2  Outbound RPS/Vendor    → V1 outbound drops to ~0; V2 flat",
      "Panel  8  Outcome Dist.          → A-CIRCUIT_BREAKER_OPEN and B-CIRCUIT_BREAKER_OPEN rise for V1 traffic"
    ))
    .pause(30.seconds)
    .exec(http("phase3-v1-recovery")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .exec(ScenarioConsole.phase(
      "PHASE 3 / 3  |  60–120 s  |  V1: 20 ms 0% err  (recovery — next HALF_OPEN probes will succeed)",
      "Panel  9  Emulator Config        → V1 steps back to 0% error rate",
      "Panel  5  Circuit Breakers       → v1-A and v1-B: HALF_OPEN → probes succeed → CLOSED",
      "Panel  2  Outbound RPS/Vendor    → V1 traffic climbs back; V2 unchanged",
      "Panel  8  Outcome Dist.          → CB_OPEN outcomes collapse; A-OK and B-OK recover"
    ))

  private val loadScenarioA = scenario("error-rate-spike-a")
    .feed(feeder)
    .exec(
      http("route-a")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadScenarioB = scenario("error-rate-spike-b")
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
      global.responseTime.percentile4.lt(2000)
    )
}
