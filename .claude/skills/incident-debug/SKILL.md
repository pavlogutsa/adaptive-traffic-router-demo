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
