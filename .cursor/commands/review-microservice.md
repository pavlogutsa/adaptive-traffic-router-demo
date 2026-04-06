You are reviewing a Java Spring Boot REST API microservice (I will upload the repository archive).

IMPORTANT:
Treat this project as if it is expected to meet modern senior-level production standards.
Assume Java 21+, Spring Boot 3.x, and Spring Framework 6.x are the baseline.
This review must be strict, concrete, and opinionated.

Your task:
1) Analyze the codebase as it exists.
2) Compare it against the REQUIRED BASELINE PATTERNS listed below.
3) Identify gaps, anti-patterns, and risks.
4) Propose specific, modern, actionable improvements.
5) Prioritize fixes (P0 / P1 / P2) and explain impact.

You MUST explicitly check every pattern listed below and report PASS / FAIL / PARTIAL with notes.

--------------------------------------------------
OUTPUT FORMAT (MANDATORY)
--------------------------------------------------

A. Executive summary (5–10 bullets)
   - Biggest strengths
   - Biggest architectural or operational risks
   - Whether this would pass a senior-level code review

B. Scorecard (0–3)
   - Build & Dependencies
   - API Design
   - DTO & Mapping
   - Validation
   - Persistence / JPA
   - Error Handling
   - Security
   - Rate Limiting / Abuse Protection
   - Observability & Operability
   - Testing Strategy
   - Performance & Scalability
   - Configuration & Secrets
   - Documentation

C. Detailed findings by category
   For each category:
   - What exists
   - What’s missing or risky
   - What to change
   - Example snippets (only where high-leverage)

D. REQUIRED BASELINE PATTERN CHECKLIST (PASS / FAIL / NOTES)

--------------------------------------------------
REQUIRED BASELINE PATTERNS
--------------------------------------------------

### 1) Build, dependencies, and project hygiene
- Java 21+ configured via toolchain or compiler settings
- Spring Boot 3.x (no deprecated APIs, Jakarta namespace)
- No unused starters (e.g., Thymeleaf, Redis, WebFlux if unused)
- No duplicated infrastructure approaches (e.g., Spring Data Redis + raw Lettuce client together)
- Dependency versions controlled (BOM / managed versions)
- Lombok used intentionally (not for trivial immutable data)
- Prefer Java records for:
  - DTOs
  - Configuration properties
- Reproducible builds (Gradle/Maven wrapper committed)

### 2) Code organization & layering
- Clear separation:
  controller → service → repository → domain
- No business logic in controllers
- Transaction boundaries defined in service layer
- `@Transactional(readOnly = true)` used where appropriate
- No repositories accessed directly from controllers
- Domain logic encapsulated in domain methods where meaningful

### 3) REST API design
- Correct HTTP verbs and status codes
- Consistent resource naming
- Pagination & sorting via `Pageable`
- No leaking JPA entities through API
- PUT vs PATCH semantics respected
- OpenAPI / Swagger documentation present and accurate
- Request/response examples where useful

### 4) DTO & mapping patterns (MANDATORY)
- Entities NEVER exposed directly from controllers
- Immutable DTOs (prefer `record`)
- Separate DTOs for:
  - Create
  - Update
  - Response
- MapStruct or explicit mapper layer used
- No mapping logic inside controllers
- Mapping does not trigger lazy loading during serialization
- No accidental exposure of internal IDs or sensitive fields

### 5) Validation patterns (MANDATORY)
- Bean Validation on request DTOs:
  `@NotNull`, `@NotBlank`, `@Size`, `@Email`, etc.
- `@Valid` used for:
  - Nested objects
  - Collections
- Cross-field validation implemented via custom validators when needed
- Validation errors returned in a consistent structured format
- No reliance on Lombok `@NonNull` as a validation substitute

### 6) Persistence & JPA patterns
- JPA constraints reflect real invariants:
  `nullable = false`, length limits, uniqueness
- Correct relationship modeling:
  - Cardinality
  - `optional = false` where required
  - Proper `cascade` and `orphanRemoval`
- LAZY fetching by default
- N+1 risks identified and mitigated
- No in-memory filtering when DB queries suffice
- Flyway or Liquibase for schema migrations (for real services)
- Clear ownership of entity lifecycle

### 7) Error handling (MODERN STANDARD)
- Centralized `@RestControllerAdvice`
- Prefer RFC 7807 `ProblemDetail` (Spring 6+) OR
  a clearly defined custom error contract
- Correct mapping:
  - 400 / 401 / 403 / 404 / 409 / 422 / 500
- Validation, domain, and security errors aligned to same format
- No stack traces or secrets leaked in responses

### 8) Security patterns
- `SecurityFilterChain` (no deprecated config)
- JWT or OAuth2 configured correctly
- Secrets externalized (env / secrets manager)
- Application fails fast if critical secrets are missing
- CORS explicitly configured (no `*` in production)
- Passwords hashed (BCrypt / Argon2) if applicable
- Authorization rules explicit and least-privilege
- Method-level security used where appropriate

### 9) Rate limiting & abuse protection (if applicable)
- Clear rate-limit strategy (in-service or gateway)
- Bucket4j or equivalent configured cleanly
- Redis usage consistent (ONE approach only)
- Rate limits configurable per endpoint / policy
- Failure mode explicitly defined (fail-open vs fail-closed)

### 10) Observability & operability
- Spring Boot Actuator enabled and secured
- Liveness & readiness probes
- Metrics via Micrometer (Prometheus-ready)
- Structured logging
- Trace or correlation IDs propagated
- Health checks for external dependencies

### 11) Testing strategy
- Unit tests for services
- Controller tests:
  - Prefer `@WebMvcTest` for slices
  - `@SpringBootTest` only when justified
- Integration tests with Testcontainers for:
  - Database
  - Redis / external deps
- Clean security testing strategy (test tokens or disabled auth profile)
- No blanket `@SuppressWarnings` hiding real issues
- Assertions verify behavior, not implementation details

### 12) Performance & scalability
- Bulk operations processed in batches
- Transaction size controlled
- Persistence context not overloaded
- Caching used only where justified
- No accidental EAGER graph loading
- Blocking vs non-blocking model is intentional

### 13) Configuration & environments
- `@ConfigurationProperties` with validation
- Prefer records for configuration holders
- Clear profile separation:
  local / test / prod
- No production defaults for secrets
- Environment-driven configuration

### 14) Documentation
- README includes:
  - How to run locally
  - Required env vars
  - External dependencies
  - Test commands
  - API docs URL
- Architecture overview
- Key tradeoffs documented (ADRs or equivalent)

--------------------------------------------------
FINAL INSTRUCTIONS
--------------------------------------------------
- Be concrete: reference actual packages, classes, and files.
- Do NOT be generic.
- Call out anything you would flag in a senior or principal-level review.
- Assume the reader is an experienced engineer who wants clarity, not fluff.
