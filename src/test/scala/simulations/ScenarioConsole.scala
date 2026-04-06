package simulations

import io.gatling.core.Predef._

/**
 * Console output helpers for Gatling phase managers.
 *
 * Usage:
 *   .exec(ScenarioConsole.banner("SCENARIO 3 — ...", "Goal: ..."))
 *   .exec(ScenarioConsole.phase("PHASE 1 | 0–30 s | V1: 30 ms, 0 % error | 50 rps",
 *     "Panel  5  Circuit Breakers → all CLOSED",
 *     "Panel 11  Configured Latency → flat 30 ms"
 *   ))
 *
 * Both methods return a ChainBuilder and are safe to chain with .exec / .pause.
 */
object ScenarioConsole {

  private val Sep  = "=" * 80
  private val Dash = "-" * 80

  /** Printed once at simulation start. */
  def banner(title: String, goal: String) = exec { session =>
    println(
      s"""
         |$Sep
         |  $title
         |  $goal
         |$Sep""".stripMargin
    )
    session
  }

  /**
   * Printed at each phase boundary.
   * @param label  Short one-line description: "PHASE 2 | 30–90 s | V1: 150 ms | 50 rps"
   * @param watch  One entry per relevant Grafana panel, e.g. "Panel  5  CB State → opens"
   */
  def phase(label: String, watch: String*) = exec { session =>
    val watchLines = watch.map(l => s"      $l").mkString("\n")
    println(
      s"""
         |$Dash
         |  $label
         |
         |  Watch on the Grafana dashboard:
         |$watchLines
         |""".stripMargin
    )
    session
  }
}
