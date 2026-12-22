#!/usr/bin/env python3
"""Compare redacted platform observations without computing or applying promotions."""

import argparse
from collections import Counter
from dataclasses import dataclass
import json
from pathlib import Path


MODES = ("fixed-kit", "mixed-combo", "quantity")
STAGES = ("storefront", "cart", "checkout", "order")


def units(value, minimum=0):
    if type(value) is not int or value < minimum:
        raise ValueError("Expected an integer of at least " + str(minimum))
    return value


def reference(value):
    if not isinstance(value, str) or not value or value != value.strip():
        raise ValueError("Expected a non-empty reference")
    return value


def variants(rows):
    counts = Counter()
    for row in rows:
        counts[reference(row["variant"])] += units(row["quantity"], 1)
    if not counts:
        raise ValueError("Expected at least one variant")
    return counts


@dataclass(frozen=True)
class Quote:
    currency: str
    lines: Counter
    discounts: tuple
    net: int

    @classmethod
    def read(cls, snapshot):
        # Sum matching lines only after preserving both the variant and unit price.
        lines = Counter()
        for row in snapshot["lines"]:
            lines[reference(row["variant"]), units(row["unit"])] += units(row["quantity"], 1)
        discounts = tuple(sorted((reference(key), units(amount, 1))
                                 for key, amount in snapshot["discounts"].items()))
        currency = reference(snapshot["currency"])
        net = units(snapshot["net"])
        if net != sum(unit * qty for (_, unit), qty in lines.items()) - sum(amount for _, amount in discounts):
            raise ValueError("Merchandise net does not match the observed lines and discounts")
        return cls(currency, lines, discounts, net)

    def quantities(self):
        counts = Counter()
        for (variant, _), quantity in self.lines.items():
            counts[variant] += quantity
        return counts


def check_purchases(case):
    promotion = reference(case["promotion"])
    selected = variants(case["selection"])
    currency = reference(case["currency"])
    for name in ("single", "stacked"):
        purchase = case[name]
        quote = Quote.read(purchase["cart"])
        if quote.currency != currency or quote.quantities() != selected:
            raise ValueError(f"{name}: cart currency or variants differ from the selection")
        for stage in STAGES:
            if Quote.read(purchase[stage]) != quote:
                raise ValueError(f"{name}: {stage} differs from the cart")
        expected = purchase["expected_discounts"]
        if not isinstance(expected, dict) or dict(quote.discounts) != expected:
            raise ValueError(f"{name}: applied discounts differ from the planned outcome")
        if name == "single" and set(expected) != {promotion}:
            raise ValueError("single: expected the campaign benefit alone")
        if name == "stacked":
            other = reference(purchase["competing_promotion"])
            if other == promotion or not set(expected) <= {promotion, other} or not expected:
                raise ValueError("stacked: expected the campaign, a competing promotion, or both")

    after = case["removal"]
    removed = variants(after["removed"])
    if removed - selected:
        raise ValueError("removal: removed variants were not selected in that quantity")
    quote = Quote.read(after["cart"])
    if quote.currency != currency or quote.quantities() != selected - removed:
        raise ValueError("removal: remaining cart variants or currency differ")
    if promotion in dict(quote.discounts):
        raise ValueError("removal: campaign benefit survived a disqualifying removal")
    if quote != Quote.read(after["expected_cart"]):
        raise ValueError("removal: remaining cart prices, discounts or net differ from the planned outcome")


def check_stock(case):
    # Both cancellation runs use independent sales of the same selected variants.
    sold = variants(case["selection"])
    original_order = Quote.read(case["single"]["order"])
    for label in ("restock", "no_restock"):
        run = case["cancellation"][label]
        reference(run["location"])
        if run["status"] != "cancelled" or variants(run["sold"]) != sold:
            raise ValueError(f"{label}: cancellation or sold variants differ")
        if Quote.read(run["order"]) != original_order:
            raise ValueError(f"{label}: cancelled order merchandise differs from the original order")
        original, after_sale, after_cancel = (
            {reference(variant): units(count) for variant, count in run[stage].items()}
            for stage in ("before", "after_sale", "after_cancel")
        )
        if not (original.keys() == after_sale.keys() == after_cancel.keys()) or sold.keys() - original.keys():
            raise ValueError(f"{label}: incomplete inventory snapshot")
        expected_after_sale = {variant: count - sold[variant] for variant, count in original.items()}
        if after_sale != expected_after_sale:
            raise ValueError(f"{label}: stock change differs from sold variants")
        if after_cancel != (original if label == "restock" else after_sale):
            raise ValueError(f"{label}: cancellation stock differs from requested restoration")


def check_evidence(data):
    if data["mode"] not in MODES:
        raise ValueError("Unknown promotion mode")
    check_purchases(data)
    check_stock(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path, help="Anonymized JSON for one mode")
    args = parser.parse_args()
    try:
        check_evidence(json.loads(args.file.read_text(encoding="utf-8")))
    except (OSError, KeyError, TypeError, AttributeError, ValueError) as exc:
        parser.exit(1, f"Evidence inconsistent or incomplete: {exc}\n")
    print("Observations agree for the supplied case. Their origin and launch eligibility require review.")


if __name__ == "__main__":
    main()
