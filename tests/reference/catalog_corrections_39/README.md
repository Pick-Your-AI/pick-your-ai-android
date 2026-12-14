# Synthetic catalog correction reference

This isolated, fictional fixture models saved evidence and dated notices. A saved
build keeps its original last-known metadata; a correction becomes effective only
at its explicit timestamp and remains separate from the recorded evidence. Price
changes and new releases do not silently rewrite saved builds. Retractions and
unresolved replacements do not create a current known value. Reevaluation requires
an explicit request and exact evidence. The sample source policies and dates are
invented test inputs, not approved source rights or production freshness rules.

Run `python3 -m unittest discover -s tests/reference/catalog_corrections_39 -v`.
This reference reads local synthetic data and performs no feed access, persistence,
scheduling, promotion or inference. It does not implement a production contract,
accept #22 or #27, or complete #39's receiving review.
