We are building a REST RoutingService, that takes critical latency bounded calls on endpoint A, with latency budget of 200ms. And it also takes non-latency critical calls on endpoint B. Endpoint A has a projected stable throughput of 500rps. Endpoint B has non-stable throughput, ranging from 0 and up to 500rps during the bursts. Both endpoint A and endpoint B proxy the synchronous calls to vendors V1 and V2, which have expected 100rps and 200rps throughput respectively. The vendor choice depends on request data and is not predictable. Vendors are not interchangeable and requests are not failing over from one vendor to another. We do not retry requests to vendors. We fail fast on incoming requests if they cannot be satisfied. We protect RoutingService from melting down by failing fast on the endpoint calls that we cannot serve, bulkheads per vendor V1 and V2 with preconfigured number of threads and queue size and rate limiters. Describe the design where two groups of RoutingService pods, serving endpoints A and B respectively, pros and cons of this design, projected configuration of bulkheads thread counts and queue sizes and rate limiters for vendors V1 and V2, in both groups A and B. Provide as much elaborate reasoning as possible for why we chose this design over having the same group of pods serving both endpoints, and explain all your calculations elaborately. Explain how do we configure rate limiters when V1 and V2 throughput is constant, and we have more than one RoutingService pod hitting them, in both designs 1) and 2). Ando how many pods do you recommend for each design variant.
Design Summary: RoutingService — Split Pod Groups (Endpoint A vs Endpoint B) with Per-Vendor Bulkheads + Global Distributed Rate Limits

0) Executive summary (plain English)

We are building a RoutingService with two endpoints:

Endpoint A: latency-critical. For every request we either return data within 200ms, or we fail fast (return “no data”) quickly.

Endpoint B: not latency-critical. It can tolerate slower responses, but it still must not overload our service or vendors.

Both endpoints make a synchronous (blocking) call to exactly one vendor:

Vendor V1 supports about 100 requests/second

Vendor V2 supports about 200 requests/second
The vendor choice depends on request data and is not predictable. Vendors are not interchangeable and there is no failover (we never reroute a request from V1 to V2 or vice versa). We also do not retry vendor calls.

Because combined incoming traffic can reach 1000 rps (A 500 + B 500 burst) but vendors together can only handle 300 rps, the service must reject excess requests early. If we do not, we will overload internal resources, cause timeouts, and break the 200ms latency requirement for Endpoint A.

Chosen design: run two separate deployments (two pod groups):

Group A pods serve Endpoint A only

Group B pods serve Endpoint B only

We protect vendors and our service using:

Global distributed rate limiting per vendor (shared across all pods) so we never exceed vendor capacity.

Per-vendor bulkheads in each service instance (dedicated thread pools) so one vendor cannot consume all service threads.

Fail-fast admission (no queueing for A; bounded queueing for B) so the service remains stable under overload.

1) Problem statement and why protection is required

Incoming traffic

Endpoint A: stable ~500 rps

Endpoint B: bursty 0–500 rps

Peak incoming: up to 1000 rps

Outgoing capacity

Vendor V1: 100 rps

Vendor V2: 200 rps

Total vendor capacity: 300 rps

Consequence

At peak, 700 rps cannot be served no matter how many pods we run, because the vendors cannot take that many calls. If we allow those requests to enter the system and “wait”, they will:

pile up in queues,

consume threads,

increase memory pressure,

increase GC pauses,

cause latency explosions (especially for Endpoint A),

and eventually trigger timeouts / meltdown behavior.

Therefore, the design must ensure:

we never send more than 100 rps to V1 and 200 rps to V2 (global),

we never allow internal resources (threads/queues) to grow without bound,

we reject quickly when capacity is unavailable.

2) Key concepts explained (for non-specialists)

Rate limiter (what it means)

A rate limiter is a gate that controls how many requests per second are allowed through.

If the vendor can handle 100 requests per second, the rate limiter ensures we never exceed 100 requests per second to that vendor.

If more requests come in, the extra ones are rejected immediately (“no data”).

Think of it like a toll booth with 100 tickets per second. If tickets run out, cars turn away instead of creating a traffic jam in the city.

Bulkhead (what it means)

A bulkhead is a safety wall that prevents one slow or overloaded dependency from consuming all of our resources.

If Vendor V1 becomes slow, without bulkheads it could occupy many threads and starve everything else.

With bulkheads, V1 has a dedicated limited “work area” (threads and a queue). When it is full, we reject new V1-bound requests immediately.

Think of a ship with watertight compartments: if one compartment floods, the ship doesn’t sink.

Threads and queue (what they mean in our case)

Because vendor calls are synchronous (blocking), we need threads to do them.

Thread pool size = how many vendor calls we can run at the same time.

Queue size = how many additional vendor calls we allow to wait when all threads are busy.

For Endpoint A (200ms budget), waiting in a queue is deadly. If a request waits 50–100ms in a queue before it even calls the vendor, it will likely miss the 200ms budget. So A must have no queue (or essentially zero).

For Endpoint B, some bounded waiting is okay, but it must be bounded so bursts don’t create huge backlogs.

3) Chosen architecture: two separate pod groups

3.1 Deployment layout

RoutingService-A deployment (Group A pods):

exposes Endpoint A

tuned for low latency, fail fast, no queue

RoutingService-B deployment (Group B pods):

exposes Endpoint B

tuned for burst absorption (bounded queue), best-effort

Both deployments call V1 and V2 as needed.

3.2 Why two deployments (main rationale)

With a shared pool of pods (one deployment serving both A and B), Endpoint B bursts can harm A even if vendor rate limits exist. Why?

Because B doesn’t only compete for vendor capacity; it also competes for service-side resources:

CPU time in the JVM (request parsing, logging, metrics)

memory allocations and GC

connection pools

thread scheduling overhead

any shared executor pools (request threads, vendor threads if shared)

In a shared deployment, a burst of B requests can:

increase CPU/GC pressure,

occupy request threads,

saturate vendor bulkhead threads/queues,
and A requests arriving at the same time may get delayed enough to break the 200ms budget.

Splitting deployments creates hard isolation:

B bursts cannot consume A’s CPU/memory/GC budget.

B cannot occupy A’s internal worker threads.

A retains stable performance characteristics.

This is the fundamental reason we choose Design 2.

4) Vendor capacity is global: we must use a distributed rate limiter

We have multiple pods (replicas). Vendors see the sum of all calls from all pods.

So we implement one global limiter per vendor backed by Redis.

Implementation choice (best fit): Bucket4j + Redis (distributed token bucket)

We will use:

Bucket4j for token-bucket logic

Redis as the shared storage / coordination layer

integrate at call sites (before vendor call)

keep Resilience4j for bulkheads (thread pools), timeouts, circuit breakers if needed (but we are explicitly not retrying)

Why Bucket4j + Redis:

Bucket4j natively supports token bucket semantics and distributed backends.

Redis provides atomic operations and is a common, fast coordination store.

This gives us a true “global cap” even with many pods and autoscaling.

How token bucket works (plain English)

Each vendor gets a “bucket of tokens” that refills at a fixed rate:

V1 bucket refills at 100 tokens/second

V2 bucket refills at 200 tokens/second

Each vendor call requires 1 token.

If token exists → call is allowed

If no token → we immediately return “no data” (fail fast)

This ensures we never exceed vendor throughput in aggregate.

5) A vs B capacity allocation policy (vendor capacity is limited)

Because A is latency critical and has stable demand, we allocate most vendor capacity to A and some to B. This avoids the situation where B bursts consume all vendor capacity and A requests get rejected during normal operation.

Proposed fixed allocation (simple, deterministic)

Vendor V1 (100 rps):

A share: 80 rps

B share: 20 rps

Vendor V2 (200 rps):

A share: 160 rps

B share: 40 rps

We enforce this by creating separate token buckets per vendor per endpoint group:

V1-A bucket: 80 rps

V1-B bucket: 20 rps

V2-A bucket: 160 rps

V2-B bucket: 40 rps

So even if B bursts massively, it cannot consume A’s reserved vendor capacity.

Note: Vendor choice is not predictable. This allocation is not based on vendor selection; it’s a safety partition. If A ends up having high V1 demand, it will hit the V1-A bucket and fail fast above 80 rps. That is correct and stable behavior.

6) Bulkhead design (per vendor, per group) — Spring Boot choice

We will implement vendor isolation using dedicated thread pools per vendor in each deployment (Group A and Group B), because vendor calls are synchronous and blocking.

Group A has:

Thread pool for V1 calls

Thread pool for V2 calls

Group B has:

Thread pool for V1 calls

Thread pool for V2 calls

Each thread pool has:

a fixed number of threads

a bounded queue (A: zero; B: bounded > 0)

We will use Resilience4j ThreadPoolBulkhead for this.

7) Calculations: choosing thread counts and queue sizes

7.1 The sizing model

To decide how many threads a vendor pool needs, we need an estimate of vendor response time. Because we don’t have measured latency in this prompt, we must pick a conservative planning number.

We size for vendor call time p95 around 150ms (0.15s). This is not a claim; it’s a defensive planning assumption suitable for architecture review. If real measured p95 is different, we adjust.

Base concurrency needed to sustain a given throughput is:

concurrency ≈ rps × seconds_per_call

Then we add headroom because real systems have variance:

threads ≈ concurrency × safety_factor

Use safety_factor = 2.0 to handle jitter, tails, unevenness.

So:

threads ≈ rps × 0.15 × 2
threads ≈ rps × 0.30

7.2 Group A thread sizing (latency critical)

Group A vendor token rates:

V1-A: 80 rps

V2-A: 160 rps

Threads:

V1-A threads ≈ 80 × 0.30 = 24

V2-A threads ≈ 160 × 0.30 = 48

Group A pools

V1 pool: 24 threads

V2 pool: 48 threads
Queue sizes (Group A):

Queue = 0 for both pools

Why queue=0 for A:

A has 200ms end-to-end budget.

queueing adds waiting time before the vendor call starts.

waiting is unpredictable and causes p95/p99 spikes.

fail-fast is preferable to “slow success” for A.

7.3 Group B thread sizing (best-effort)

Group B vendor token rates:

V1-B: 20 rps

V2-B: 40 rps

Threads:

V1-B ≈ 20 × 0.30 = 6

V2-B ≈ 40 × 0.30 = 12

Group B pools

V1 pool: 6 threads

V2 pool: 12 threads

Queue sizes (Group B):
B can queue a bit to absorb short bursts, but must remain bounded.

We choose queue sizes based on “how much burst do we allow to wait”.
A reasonable starting point:

V1-B queue: 100

V2-B queue: 200

Why bigger queue for V2:

V2 has higher throughput and can drain a queue faster.

These are starting values; we tune using metrics:

queue depth

time spent waiting

request drop rate

8) End-to-end request handling (step-by-step)

Endpoint A request lifecycle (Group A pods)

Receive request

Parse + validate (must be lightweight)

Determine vendor (V1 or V2) from request data

Acquire token from the global bucket for that vendor in A class

if no token → fail fast (“no data”)

Submit work to that vendor’s thread pool bulkhead

if no thread available (and queue=0) → fail fast (“no data”)

Perform synchronous vendor call with strict timeout budget

Return result (“data”) if vendor responded in time, otherwise fail fast (“no data”)

Endpoint B request lifecycle (Group B pods)

Same steps, but:

token bucket is B-class bucket

thread pool is B pool

if pool busy, request can enter bounded queue; if queue full, fail fast

9) Pod counts and scaling recommendations

Key point

Adding pods does not increase vendor throughput. Vendors cap completed calls.

Pods are sized for:

CPU cost of handling incoming requests (including rejected ones)

resilience (pod loss)

smoothing load distribution

avoiding local hotspots (connection pools, JVM pauses)

Recommended pod counts (initial)

Design 2 (chosen split)

Group A: 4 pods

stable, HA-friendly

isolates latency-critical path

Group B: 2 pods

vendor token allocation for B is small (60 rps total), so B doesn’t need many pods

B’s burst will be mostly rejected by token buckets and queue caps, not “handled”

So start:

A = 4 pods

B = 2 pods

If B traffic causes heavy CPU even when rejected (e.g., expensive request parsing/validation), increase B to 3–4 pods. Otherwise 2 is sufficient.

Design 1 (for comparison only: shared pods serving A+B)

If we had one shared deployment, we would need extra pods to reduce interference and hotspots. A reasonable starting point would be:

6 pods (not because of vendor throughput, but to reduce per-pod contention under bursts)

However, even with 6 pods, shared deployments still risk A tail-latency issues due to B bursts. That’s why we are not choosing it.

10) How rate limiters work with multiple pods (Design 1 vs Design 2)

This is the heart of the distributed limiter choice.

The problem with local per-pod limits

If we tried “each pod enforces its own limit”:

with N pods, we set V1 limit = 100/N per pod, V2 = 200/N per pod
But in real life:

traffic is not perfectly even

pods come and go

some pods are slower
Result:

you either exceed vendor limits or underutilize them.

The distributed limiter solves it

With Bucket4j + Redis:

all pods share the same global buckets

token consumption is coordinated centrally

vendor caps are honored regardless of pod count and load imbalance

Design 1 distributed limiter structure (shared A+B pods)

You would still need two classes inside the same pods (A and B) because otherwise B bursts could consume all vendor tokens and starve A.

So even in Design 1, you’d still have:

V1-A and V1-B buckets

V2-A and V2-B buckets
But A and B would still share CPU/memory/GC in the same pods—so A can still suffer latency from B.

Design 2 distributed limiter structure (split pods)

Design 2 is cleaner:

Group A pods only consume A buckets

Group B pods only consume B buckets
No need for per-request prioritization inside a pod. Isolation is structural.

11) Pros and cons of Design 2 vs Design 1 (why we chose Design 2)

Pros (why Design 2 is better)

Latency protection for Endpoint A
B bursts cannot cause:

CPU saturation in A pods

memory pressure / GC pauses in A pods

request-thread contention in A pods

Deterministic capacity partitioning
Even if B bursts, A retains its reserved vendor capacity via dedicated token buckets.

Simpler tuning
A configuration can be strict:

queue=0

small timeouts

fail fast
B configuration can be tolerant:

bounded queue

different timeouts

Clear monitoring
Metrics for A and B are separate:

A dashboard focuses on latency and quick rejection

B dashboard focuses on burst behavior and controlled shedding

Cons (cost/ops tradeoffs)

More deployments
Two sets of pipelines/configs/dashboards.

Potentially higher baseline cost
You keep A pods always available even if B is idle (but A is stable anyway).

More configuration surface area
More knobs, but also more clarity.

12) Configuration summary (the numbers)

Global distributed token buckets (Bucket4j + Redis)

V1-A: 80 rps

V1-B: 20 rps

V2-A: 160 rps

V2-B: 40 rps

Group A (Endpoint A) — Resilience4j ThreadPoolBulkhead

Vendor V1 pool:

threads 24

queue 0

Vendor V2 pool:

threads 48

queue 0

Retries: none

Failover: none

Fail fast on token denial or bulkhead saturation

Group B (Endpoint B) — Resilience4j ThreadPoolBulkhead

Vendor V1 pool:

threads 6

queue 100

Vendor V2 pool:

threads 12

queue 200

Retries: none

Failover: none

Fail fast on token denial or when queue is full

Pods

Group A: 4 pods

Group B: 2 pods

13) What we will validate in review / after rollout

Actual vendor p95 latency and error rates (to adjust thread sizing)

A end-to-end latency p95 staying within 200ms for served requests

Rejection happens early (not after waiting)

Vendor call rate never exceeds 100 rps (V1) and 200 rps (V2)

B bursts produce controlled rejection rather than service degradation