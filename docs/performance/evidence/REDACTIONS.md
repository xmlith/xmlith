# Redactions in the published benchmark evidence

The files in this directory are copies of the original measurement records. Only identifying local
details were replaced; every measured value, verdict, timing, load figure and process CPU share is
unchanged. Replacement tokens:

| Replaced | Token | Occurrences |
|---|---|---|
| local development tool processes | `<dev-tool>` | 23 |
| home directories | `<home>` | 10 |
| user names | `<user>` | 4 |

Files with replacements:

- `bench-results/m9-final-p1/host-during.txt`: local development tool processes ×13, home directories ×4
- `bench-results/m9-final-p1/host-end.txt`: home directories ×2
- `bench-results/m9-final-p2-r1/host-during.txt`: local development tool processes ×4
- `bench-results/m9-final-p2-r1/host-end.txt`: local development tool processes ×2
- `bench-results/m9-final-p3/environment.txt`: home directories ×2
- `bench-results/m9-final-p4-r1-validate/host-during.txt`: local development tool processes ×2
- `bench-results/m9-p7-100g/generate.txt`: user names ×4
- `bench-results/m9-p7-100g/host-start.txt`: local development tool processes ×2, home directories ×2
