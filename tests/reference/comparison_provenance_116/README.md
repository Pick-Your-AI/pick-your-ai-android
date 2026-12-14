# Synthetic comparison provenance reference

This narrow offline fixture composes the #39 catalog reader from PR #880 with
caller-supplied fictional scenario bases. Each result retains its own input,
saved snapshot, evaluation, exact price evidence, source, observation date and
current status. Unequal conditions are reported and no savings claim is made.
The reader does not calculate costs, perform a refresh, access providers or
persist records. Dates and values are invented, not real pricing or policy.

PR #814's archive crash tests cover a different Kotlin storage interface; they
do not make this in-memory fixture durable. The current partial-cost PR #851
exercises Android presentation and supplies no compatible Python cost interface.
Neither prerequisite is accepted by this fixture. This does not duplicate the
selected-cost admission tests in #838/#856 or complete #116.

Run `python3 -m unittest discover -s tests -p 'test_comparison_provenance_116.py' -v`.
