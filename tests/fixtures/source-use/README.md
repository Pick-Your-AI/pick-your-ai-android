# Synthetic catalog input

`fictional-catalog.json` contains invented identities, not real source records or
rights determinations. `python3 -m unittest discover -s tests -p 'test_source_use_synthetic_catalog.py'`
exercises each of the six use proposals separately against the existing offline
source-use gate. Each must be blocked as an unknown source. The test pins the
proposal to the current register bytes at runtime; it performs no network access,
ingestion, promotion, or modification of the register. This fixture does not
establish production rights or satisfy the receiving review for Android #22.
