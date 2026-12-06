# Security policy

## Supported versions

Xmlith is in public preview. Security fixes are made on the `main` branch and released in the next version.

| Version | Supported |
|---|---|
| 0.9.x (preview) | yes — latest release only |
| older snapshots | no |

## Reporting a vulnerability

Please **do not** report security vulnerabilities in public issues, discussions or pull requests.

Report them privately through GitHub's private vulnerability reporting: open the repository's **Security** tab and choose
**Report a vulnerability** (<https://github.com/xmlith/xmlith/security/advisories/new>). Include the affected version or
commit, a minimal reproducing input or program, and the impact you observed.

What to expect:

- an acknowledgement as soon as possible, normally within a few working days;
- an assessment and, for confirmed issues, a fix and a coordinated disclosure date agreed with you;
- credit in the advisory if you wish.

## Scope

Xmlith parses untrusted XML. Issues of particular interest include, for example, failures of the documented resource
limits (depth, size, entity expansion, attribute counts), external resource access that the documented defaults should
prevent (XXE, external DTDs, XInclude, stylesheet or schema fetching), unbounded memory or CPU consumption on hostile
input, and information disclosure in diagnostics. See the security documentation in `docs/operations/security.md`.
