# Comparing timing samples

`scripts/compare_performance_samples.py` compares nearest-rank p95 values for
one declared workload and environment. It requires at least 30 nonnegative,
finite samples in each group, bounded to 1e12 and six decimal places, and rejects mismatched journey, dataset, device,
OS build, configuration, mode or unit. The caller supplies the allowed absolute
p95 increase in the same unit; equality passes. Exit codes are 0 for within the
supplied threshold, 1 for a regression and 2 for invalid input.

For an entirely fictional example, run:

```sh
python3 scripts/compare_performance_samples.py scripts/fixtures/performance/fictional-regression.json
```

The example exits 1: baseline p95 is 128 ms, candidate p95 is 131 ms, and the
fictional threshold is 2 ms. These values are invented solely to exercise the
comparison. They are not measurements or approved budgets.

The script checks declarations and arithmetic only; it does not authenticate
inputs, verify matching thermal or background conditions, inspect traces, select
budgets, or establish release acceptance. Preserve the raw observations and
provenance and follow the [performance protocol](ACCEPTANCE_BASELINE.md#performance-protocol-and-unresolved-budgets).
Compare other statistics and individual frame traversals separately; a passing p95
comparison alone cannot establish an A07/A08 pass. Physical optimized-build
measurements and receiving decisions remain necessary for #71.
