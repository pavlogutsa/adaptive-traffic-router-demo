# Resilience Review

Use this skill to evaluate actual resilience behavior in this repository.

## Instructions

Review the codebase. Do not generate upgrade plans, migration templates, placeholders, or generic checklists.

Focus only on resilience mechanisms actually present in code and configuration.

## Analyze

1. Identify all external/vendor/network calls
2. Find actual implementations or configs for:
   - timeouts
   - retries
   - circuit breakers
   - bulkheads
   - rate limiting
   - fallback behavior
3. Determine whether retries are safe and idempotent
4. Look for risks:
   - duplicate processing
   - retry storms
   - missing timeouts
   - shared thread pool exhaustion
   - cascading failures
   - silent failures
5. Reference exact files, classes, methods, and config keys

## Output format

### External Call Paths
- file/class/method
- target dependency
- purpose

### Current Resilience Mechanisms
- mechanism
- exact code/config location
- short explanation

### Gaps and Risks
- risk
- evidence
- impact

### Recommended Fixes
- concrete fix
- where to apply it
- why