# Pre-PR Review

Use this skill to validate changes before merging.

## Input

- git diff

## What to check

1. Breaking changes
2. Backward compatibility
3. Edge cases
4. Failure handling
5. Consistency with project patterns

## Special focus (this repo)

- Routing correctness (A/B, V1/V2)
- No duplicate processing
- Proper resilience usage
- No logic in controllers

## Output

- Risks
- Potential bugs
- Missing tests
- Suggested improvements
