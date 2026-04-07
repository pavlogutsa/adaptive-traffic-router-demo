# Vendor Emulator Design

## Overview

This repository uses a separate `vendor-emulator` Spring Boot module to simulate downstream vendor behavior.

It is not embedded inside the router service. The router and the emulators are separate applications with separate processes and separate Prometheus targets.

The emulator exists to support:

- manual testing
- Gatling load scenarios
- fault injection for latency and error conditions
- dashboard correlation between configured faults and router outcomes

## Module boundaries

### Router module

The main application:

- exposes `/api/route/a` and `/api/route/b`
- routes to vendor `V1` or `V2`
- applies rate limiting, bulkheads, circuit breakers, and time limiters
- calls the emulator over HTTP like any other downstream dependency

### Emulator module

The `vendor-emulator` module:

- is its own Spring Boot application
- exposes one simulated vendor API on `POST /`
- exposes a runtime control plane under `/control/*`
- keeps live behavior in memory via `EmulatorState`
- exports metrics with vendor tags via `EmulatorMetricsRegistry`

The router never reaches into emulator internals. Interaction is always over HTTP.

## Runtime topology

### Docker Compose

`docker-compose.yml` starts five services:

- `vendor-emulator-v1`
- `vendor-emulator-v2`
- `routing-service`
- `prometheus`
- `grafana`

Traffic flow:

```text
client
  -> routing-service:8080
    -> vendor-emulator-v1:8080  or  vendor-emulator-v2:8080
```

Control flow during tests:

```text
Gatling phase manager / curl
  -> vendor-emulator-v1:8080/control/*
  -> vendor-emulator-v2:8080/control/*
```

Prometheus scrapes:

- router metrics from the routing service
- emulator metrics from each emulator service

### Local host run

For local development without Docker:

1. Run emulator V1 on `localhost:8081`
2. Run emulator V2 on `localhost:8082`
3. Run the router with the `local` profile so `application-local.yml` points the router at those ports

Commands:

```bash
mvn spring-boot:run -pl vendor-emulator -Dspring-boot.run.jvmArguments="-DVENDOR_NAME=V1"
mvn spring-boot:run -pl vendor-emulator -Dspring-boot.run.jvmArguments="-DVENDOR_NAME=V2 -Dserver.port=8082"
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

## Public HTTP surface

### Vendor API

`POST /`

This is the endpoint the router calls through `WebClient`.

Behavior is driven by the current `EmulatorConfig` stored in `EmulatorState`.

### Control plane

The real control endpoints are implemented by `ControlController`:

- `GET /control/config`
- `POST /control/config`
- `POST /control/reset`

These endpoints are per-emulator. There is no central shared control API in the router.

## Router <-> emulator contract

The router interacts with each emulator only through HTTP:

- vendor traffic goes to `POST /`
- emulator behavior is changed through `POST /control/config`
- emulator state is reset through `POST /control/reset`

Latency, error rate, error status, and payload-validity settings directly influence:

- router outcomes such as `VENDOR_TIMEOUT` and `VENDOR_ERROR`
- circuit-breaker state transitions
- adaptive health signals and adaptive rate decisions when adaptive limiting is enabled

The emulator does not implement downstream retries or deeper network-failure simulation beyond the configured latency and HTTP error behavior.

## Live configuration model

`EmulatorConfig` contains four runtime knobs:

| Field | Meaning |
|------|---------|
| `latencyMs` | artificial sleep applied before every response |
| `errorRate` | probability from `0.0` to `1.0` that a request returns an HTTP error |
| `errorStatusCode` | HTTP status used when an error is injected |
| `payloadValid` | when `false`, success responses return `valid:false` |

Defaults:

- `latencyMs = 0`
- `errorRate = 0.0`
- `errorStatusCode = 500`
- `payloadValid = true`

The emulator stores the current config in memory. Updates take effect immediately for subsequent requests.

## Failure injection model

### Latency injection

If `latencyMs > 0`, the emulator sleeps before sending a response.

Effect on router behavior:

- the router's `WebClient` observes the full delay
- bulkhead threads remain occupied for that duration
- if the delay exceeds the router TimeLimiter deadline, the router classifies the call as `VENDOR_TIMEOUT`
- if enough slow/time-out calls accumulate, the router circuit breaker may open for that vendor

This is the main way the scenarios demonstrate timeout pressure, bulkhead pressure, and eventual breaker opening.

### Error injection

If `errorRate > 0`, each request independently rolls a random probability.

When the roll fires:

- the emulator returns an HTTP error response
- the status code is `errorStatusCode` when it is a valid error code
- otherwise the emulator falls back to HTTP `500`

Effect on router behavior:

- the router turns the HTTP error into `VendorHttpException`
- the request is classified as `VENDOR_ERROR`
- the vendor circuit breaker failure counters increase
- sustained error injection can open the breaker for that vendor

### Payload validity toggle

If `payloadValid = false`, the emulator still returns HTTP `200`, but the body contains `valid:false`.

Effect on router behavior:

- resilience layers do not treat this as an HTTP transport failure
- the router still receives a normal success response body
- this is useful for application-level payload scenarios without simulating vendor transport failure

## Fault injection effects

- Increasing `latencyMs`
  - increases downstream response time
  - increases bulkhead occupancy duration
  - may trigger adaptive rate reduction when adaptive limiting is enabled
  - may eventually contribute to circuit-breaker opening
- Increasing `errorRate`
  - increases the number of vendor HTTP failures returned to the router
  - contributes directly to circuit-breaker failure accounting
  - can accelerate transition to `OPEN`
- Setting `payloadValid=false`
  - simulates an application-level invalid payload on an otherwise successful HTTP response
  - does not represent a transport-level HTTP failure

## Control API examples

### Read current config

```bash
curl http://localhost:8081/control/config
```

### Inject latency on V1

```bash
curl -X POST http://localhost:8081/control/config   -H "Content-Type: application/json"   -d '{
    "latencyMs": 150,
    "errorRate": 0.0,
    "errorStatusCode": 500,
    "payloadValid": true
  }'
```

### Inject 70% HTTP 503 errors on V2

```bash
curl -X POST http://localhost:8082/control/config   -H "Content-Type: application/json"   -d '{
    "latencyMs": 0,
    "errorRate": 0.7,
    "errorStatusCode": 503,
    "payloadValid": true
  }'
```

### Reset emulator state

```bash
curl -X POST http://localhost:8081/control/reset
```

## Validation rules on control updates

`POST /control/config` rejects invalid config with HTTP `400` when:

- `errorRate < 0.0`
- `errorRate > 1.0`
- `latencyMs < 0`

## How the router and emulator interact

### In Docker

The router's `application.yml` points vendor base URLs at:

- `http://vendor-emulator-v1:8080`
- `http://vendor-emulator-v2:8080`

On startup, `VendorConnectivityHealthIndicator` probes each emulator's `/actuator/health` endpoint before the router is considered ready.

During request handling:

1. router admits or rejects traffic
2. if admitted, router dispatches to `V1` or `V2`
3. `WebClient` sends the outbound HTTP call to that emulator
4. emulator applies the live config and returns either success or failure
5. router maps the result into a routing outcome and records metrics

### In local runs

The same interaction happens, but `application-local.yml` points the router to:

- `http://localhost:8081`
- `http://localhost:8082`

The only difference is the host/port wiring. The control plane and failure model are the same.

## Metrics

Each emulator exports:

- `emulator_request_total{vendor}`
- `emulator_error_injected_total{vendor}`
- `emulator_configured_latency_ms{vendor}`
- `emulator_configured_error_rate{vendor}`

These are useful for correlating:

- configured fault level
- actual emulator traffic volume
- router outcomes such as `VENDOR_TIMEOUT`, `VENDOR_ERROR`, and `CIRCUIT_BREAKER_OPEN`

## Limitations

The emulator is intentionally narrow in scope. It does not simulate:

- partial responses
- connection-pool exhaustion inside the router
- TCP-level failures
- multi-hop network behavior

It is designed to model application-level latency and HTTP error behavior through a real HTTP boundary.

## Design intent

The emulator is intentionally simple:

- no persistence
- no external dependencies
- immediate runtime control changes
- one process per vendor identity

That simplicity makes it predictable enough for scenario-driven resilience testing while still exercising the router through a real HTTP boundary.
