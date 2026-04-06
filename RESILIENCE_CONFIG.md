# Resilience Configuration

This document describes the fixed resilience configuration for the adaptive-traffic-router-demo.

## Rate Limits (Fixed, In-Memory)

Per (Vendor, TrafficClass):

| Key | RPS |
|-----|-----|
| V1-A | 80 |
| V2-A | 160 |
| V1-B | 20 |
| V2-B | 40 |

## Bulkheads (Resilience4j ThreadPoolBulkhead)

| Instance | Threads | Queue |
|----------|---------|-------|
| v1-A | 24 | 0 |
| v2-A | 48 | 0 |
| v1-B | 6 | 100 |
| v2-B | 12 | 200 |

## Time Limits

| Instance | Timeout |
|----------|---------|
| v1-A, v2-A | 120ms |
| v1-B, v2-B | 300ms |

## Circuit Breakers

Configured under `resilience4j.circuitbreaker` in `application.yml`.

### Default (all instances)

- **`record-exceptions`:** `com.example.router.service.downstream.VendorHttpException` — vendor HTTP error responses are counted as failures (see `DownstreamClientSupport`).

### Common settings (v1-A, v2-A, v1-B, v2-B)

| Setting | Value |
|---------|--------|
| Sliding window size | 50 |
| Failure rate threshold | 50% |
| Wait duration in open state | 10s |
| Automatic transition open → half-open | enabled |

Half-open probe volume differs by traffic class (see below).

### A traffic (v1-A, v2-A) — additional slow-call opening

Latency-sensitive traffic can open the breaker when calls are **slow**, not only when they throw:

| Setting | Value |
|---------|--------|
| Slow call duration threshold | 80ms (~⅔ of the 120ms TimeLimiter budget) |
| Slow call rate threshold | 50% |
| Permitted calls in half-open state | 5 |

### B traffic (v1-B, v2-B)

- No slow-call thresholds (opening is driven by failure rate and recorded exceptions).
- Permitted calls in half-open state: **10**

## Vendor URLs

Configured in `router.downstream.vendors`:

- V1: `http://localhost:1080/v1` (or `http://mockserver:1080/v1` in Docker)
- V2: `http://localhost:1080/v2` (or `http://mockserver:1080/v2` in Docker)
