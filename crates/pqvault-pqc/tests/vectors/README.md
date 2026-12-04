# Independent NIST ACVP fixtures

Downloaded from the official `usnistgov/ACVP-Server` GitHub repository at commit
`c719d09ba78c58c8a2083f0967c23fafb2e088bc`. Exact original URLs, SHA-256 hashes,
byte lengths, selected groups and fixture hashes are in `PROVENANCE.json`.

Each fixture combines the original prompt test (`input`) and matching original
expected result (`expected`) by `tgId`/`tcId`. Hex values are unchanged.
No expected value was generated using PQVault or its dependencies.

ML-KEM fixtures include all ML-KEM-768 groups: 25 keygen, 25 encapsulation,
10 decapsulation and 20 key-validation cases. ML-DSA fixtures include all
25 ML-DSA-65 keygen cases and group 3's 15 external/pure deterministic signing
and 15 external/pure verification cases. Other parameter sets and signature
interfaces are intentionally excluded and are not claimed tested.
