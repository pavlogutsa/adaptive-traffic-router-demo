package simulations

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import scala.concurrent.duration._

class ScenarioBErrorRateSpikeSimulation extends Simulation {
  private val httpProtocol = http.baseUrl("http://localhost:8080").contentTypeHeader("application/json")

  private val feeder = csv("feeders/scenario_b.csv").circular

  private val loadScenarioA = scenario("downstream-error-spike-a")
    .feed(feeder)
    .exec(
      http("route-a")
        .post("/api/route/a")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val loadScenarioB = scenario("downstream-error-spike-b")
    .feed(feeder)
    .exec(
      http("route-b")
        .post("/api/route/b")
        .body(StringBody("""{"vendor":"#{vendor}","payload":#{payload},"headers":{"source":"gatling"}}"""))
        .asJson
        .check(status.is(200))
        .check(jsonPath("$.outcome").exists)
    )

  private val configScenario = scenario("emulator-config")
    .exec(http("reset-v1").post("http://localhost:8081/control/reset").asJson)
    .exec(http("reset-v2").post("http://localhost:8082/control/reset").asJson)
    .exec(http("set-v1-baseline")
      .post("http://localhost:8081/control/config")
      .body(StringBody("""{"latencyMs":20,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}"""))
      .asJson)
    .forever {
      exec(
        http("config-v2")
          .post("http://localhost:8082/control/config")
          .body(StringBody("""{"latencyMs":150,"errorRate":0.6,"errorStatusCode":500,"payloadValid":false}"""))
          .asJson
      ).pause(3)
    }

  setUp(
    loadScenarioA.inject(constantUsersPerSec(40).during(45.seconds)),
    loadScenarioB.inject(constantUsersPerSec(20).during(45.seconds)),
    configScenario.inject(atOnceUsers(1))
  ).protocols(httpProtocol)
    .assertions(
      global.successfulRequests.percent.gt(70),
      global.responseTime.percentile4.lt(5000)
    )
}
