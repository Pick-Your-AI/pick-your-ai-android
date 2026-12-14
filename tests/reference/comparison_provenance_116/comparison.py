"""Offline synthetic association of comparison inputs with dated catalog evidence."""
from copy import deepcopy


def compare(catalog, scenarios, as_of):
    """Keep each supplied scenario and its exact saved price link together.

    This reference reports mismatched input bases and evidence status only. It
    does not calculate savings, refresh prices, or establish durable storage.
    """
    if len(scenarios) != 2:
        raise ValueError("exactly two scenarios required")
    results = []
    for scenario in scenarios:
        saved = deepcopy(scenario)
        view = catalog.reopen(saved["build"], as_of)
        price = view["links"][saved["price_link"]]
        results.append({"scenario": saved, "snapshot": view["snapshot"],
                        "evaluation": view["evaluation"], "price_evidence": price})
    basis = ("workload", "period", "currency", "deployment")
    differences = [key for key in basis if results[0]["scenario"][key] != results[1]["scenario"][key]]
    return {"viewed_as_of": as_of, "scenarios": results,
            "different_conditions": differences, "savings_claim": None}
