package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

class Scenario1HappyPathSimulation extends Simulation {

  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feeder = csv("feeders/scenario_1.csv").circular

  private val phaseManager = scenario("phase-manager")
    .exec(ScenarioConsole.banner(
      "SCENARIO 1 — Happy Path",
      "Goal: Baseline — all traffic flows cleanly through both vendors at low load."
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
      "RUNNING  |  0–60 s  |  V1: 20 ms 0% err, V2: 30 ms 0% err  |  40 rps /api/route/a + 20 rps /api/route/b  (V1+V2 alternating)",
      "Panel  1  Incoming RPS         → ~60 rps total; A series ~40, B series ~20",
      "Panel  2  Outbound RPS/Vendor  → V1 and V2 each ~30 rps (alternating feeder, A+B combined)",
      "Panel  8  Outcome Dist.        → A-OK ~40 rps and B-OK ~20 rps; no RATE_LIMITED or CB_OPEN",
      "Panel  5  Circuit Breakers     → all instances CLOSED throughout",
      "Panel  6  Traffic Accounting   → incoming ~= forwarded; shed = 0%",
      "Panel  9  Emulator Config      → V1 flat 20 ms, V2 flat 30 ms, 0% error rate both"
    ))

  private val loadScenarioA = scenario("happy-path-a")
    .feed(feeder)
    .exec(
      http("route-a")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadScenarioB = scenario("happy-path-b")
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
    loadScenarioA.inject(constantUsersPerSec(40).during(60.seconds)),
    loadScenarioB.inject(constantUsersPerSec(20).during(60.seconds)),
    phaseManager.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    .assertions(
      global.successfulRequests.percent.gt(99),
      global.responseTime.percentile4.lt(500)
    )
}
