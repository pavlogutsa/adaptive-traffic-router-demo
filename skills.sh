#!/usr/bin/env bash
set -euo pipefail

# Creates Claude Code skills for this repo under:
#   .claude/skills/
#
# Run from the root of your repo:
#   bash setup-claude-skills.sh

ROOT_DIR="${1:-.}"
CLAUDE_DIR="$ROOT_DIR/.claude"
SKILLS_DIR="$CLAUDE_DIR/skills"

mkdir -p \
  "$SKILLS_DIR/trace-flow" \
  "$SKILLS_DIR/safe-refactor" \
  "$SKILLS_DIR/resilience-review" \
  "$SKILLS_DIR/incident-debug" \
  "$SKILLS_DIR/pre-pr-review" \
  "$SKILLS_DIR/routing-analysis"

cat > "$SKILLS_DIR/trace-flow/SKILL.md" <<'EOF'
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
EOF

cat > "$SKILLS_DIR/safe-refactor/SKILL.md" <<'EOF'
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
EOF

cat > "$SKILLS_DIR/resilience-review/SKILL.md" <<'EOF'
# Resilience Review

Use this skill to evaluate reliability and failure handling.

## Focus areas

- Rate limiting
- Bulkheads
- Circuit breakers
- Timeouts
- Retries (must be idempotent)

## What to do

1. Identify all external calls (vendors)
2. Check:
   - timeout configuration
   - retry logic
   - fallback behavior
3. Detect:
   - duplicate requests
   - cascading failures
   - missing protections
4. Evaluate:
   - thread safety
   - resource isolation

## Output

- Current resilience mechanisms
- Gaps / risks
- Failure scenarios
- Recommended improvements
EOF

cat > "$SKILLS_DIR/incident-debug/SKILL.md" <<'EOF'
# Incident Debug

Use this skill when analyzing failures or unexpected behavior.

## Input

- logs
- stack traces
- symptoms

## What to do

1. Identify failure type:
   - routing error
   - timeout
   - retry storm
   - vendor failure
2. Trace execution path
3. Locate exact code responsible
4. Explain:
   - why it happens
   - when it happens (conditions)
5. Identify:
   - race conditions
   - load-related issues
   - misconfiguration

## Output

- Root cause
- Code location
- Trigger conditions
- Fix approach
- Risk of recurrence
EOF

cat > "$SKILLS_DIR/pre-pr-review/SKILL.md" <<'EOF'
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
EOF

cat > "$SKILLS_DIR/routing-analysis/SKILL.md" <<'EOF'
# Routing Analysis

Analyze how traffic is distributed across vendors.

## Goals

- Validate A/B split logic
- Ensure correct vendor selection (V1/V2)
- Detect bias or imbalance

## Output

- Routing logic explanation
- Weak points
- Improvement suggestions
EOF

echo "Created Claude skills under: $SKILLS_DIR"
find "$SKILLS_DIR" -maxdepth 2 -name 'SKILL.md' | sort
