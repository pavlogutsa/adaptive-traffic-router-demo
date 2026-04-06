# Trace Flow

Use this skill when the user wants to understand how a request flows through the system.

## Context
This project is a Spring Boot traffic router with:
- A/B traffic classification
- Vendor routing (V1 / V2)
- Resilience patterns (rate limiting, bulkheads, circuit breakers, timeouts)

## What to do

1. Identify entry point (controller / API)
2. Trace execution step-by-step:
   - controllers
   - services
   - routing logic
   - vendor selection
3. Identify:
   - decision points (A/B split, routing)
   - state transformations
4. List all involved files and classes
5. Highlight:
   - failure points
   - hidden coupling
   - duplicated logic

## Output format

- Entry point
- Step-by-step flow
- Files/classes involved
- Decision points
- Failure points
- Observations / risks
