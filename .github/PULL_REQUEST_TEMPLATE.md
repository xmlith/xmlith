## Summary

<!-- What does this change do and why? Link the issue it addresses. -->

## Checklist

- [ ] Every commit is signed off (`git commit -s`) under the [Developer Certificate of Origin](../DCO).
- [ ] Tests added or updated; a bug fix includes a regression test that fails without the fix.
- [ ] `./mvnw -B verify` passes on JDK 21 (and JDK 25 if available).
- [ ] New Java files carry the Apache-2.0 header (`tools/license-headers.sh check`).
- [ ] Documentation updated (`python3 tools/docs/check-snippets.py` and `python3 tools/docs/check-links.py` pass).
- [ ] No new runtime dependency in `xmlith-api` / `xmlith-core`; no Apache Hadoop in any form.
- [ ] Incompatible API changes are listed in `CHANGELOG.md`.
