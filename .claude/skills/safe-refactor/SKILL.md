# Safe Refactor

Use this skill when modifying or restructuring code safely.

## Rules

- No breaking API changes
- Preserve existing behavior unless explicitly instructed
- Maintain backward compatibility
- Follow project conventions (Spring Boot, service layering)

## What to do

1. Analyze current implementation
2. Identify duplication / complexity
3. Propose refactor plan BEFORE changes
4. Modify only necessary files
5. Keep changes minimal and localized

## Validation

- Ensure code compiles
- Identify edge cases
- Check:
  - retry behavior
  - routing correctness
  - resilience mechanisms

## Output

- Refactor plan
- Files changed
- Risks
- Suggested follow-ups
