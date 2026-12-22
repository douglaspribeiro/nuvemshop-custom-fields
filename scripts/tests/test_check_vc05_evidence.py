import copy
from pathlib import Path
import runpy
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "check-vc05-evidence.py"
check_evidence = runpy.run_path(str(SCRIPT))["check_evidence"]


def example(mode):
    selection = [{"variant": "shirt-blue", "quantity": 2}, {"variant": "bag", "quantity": 1}]
    if mode == "quantity":
        selection = [{"variant": "shirt-blue", "quantity": 3}]

    def quote(rows, discounts):
        return {
            "currency": "BRL",
            "lines": [{**row, "unit": 1000} for row in rows],
            "discounts": discounts,
            "net": sum(row["quantity"] * 1000 for row in rows) - sum(discounts.values()),
        }

    def purchase(discounts):
        snapshot = quote(selection, discounts)
        return {**{stage: copy.deepcopy(snapshot) for stage in ("storefront", "cart", "checkout", "order")},
                "expected_discounts": discounts}

    removed = [{"variant": selection[-1]["variant"], "quantity": 1}]
    remaining = [{"variant": "shirt-blue", "quantity": 2}]
    if mode == "fixed-kit":
        removed = copy.deepcopy(selection)
        remaining = []
    case = {
        "mode": mode,
        "currency": "BRL",
        "promotion": "offer",
        "selection": selection,
        "single": purchase({"offer": 500}),
        "stacked": {**purchase({"offer": 500, "coupon": 100}), "competing_promotion": "coupon"},
        "removal": {"removed": removed, "cart": quote(remaining, {}), "expected_cart": quote(remaining, {})},
        "cancellation": {},
    }
    before = {"shirt-blue": 4, "shirt-red": 7, "bag": 3}
    after = {**before, **{row["variant"]: before[row["variant"]] - row["quantity"] for row in selection}}
    for label in ("restock", "no_restock"):
        case["cancellation"][label] = {
            "status": "cancelled", "location": "primary", "sold": copy.deepcopy(selection),
            "order": quote(selection, {"offer": 500}),
            "before": before.copy(), "after_sale": after.copy(),
            "after_cancel": (before if label == "restock" else after).copy(),
        }
    return case


class CheckEvidenceTest(unittest.TestCase):
    def test_reconciles_kit_combo_and_quantity(self):
        for mode in ("fixed-kit", "mixed-combo", "quantity"):
            with self.subTest(mode=mode):
                check_evidence(example(mode))

    def test_flags_price_changes_in_each_stage(self):
        for stage in ("storefront", "cart", "checkout", "order"):
            with self.subTest(stage=stage):
                case = example("fixed-kit")
                snapshot = case["single"][stage]
                snapshot["lines"][0]["unit"] += 50
                snapshot["net"] += 100
                with self.assertRaisesRegex(ValueError, "differs from the cart"):
                    check_evidence(case)

    def test_flags_discount_changes_even_with_same_net(self):
        case = example("mixed-combo")
        snapshot = case["stacked"]["order"]
        snapshot["discounts"] = {"offer": 600}
        with self.assertRaisesRegex(ValueError, "order differs"):
            check_evidence(case)

    def test_checks_stacking_against_planned_compatibility(self):
        case = example("quantity")
        case["stacked"]["expected_discounts"] = {"coupon": 100}
        with self.assertRaisesRegex(ValueError, "planned outcome"):
            check_evidence(case)
        for stage in ("storefront", "cart", "checkout", "order"):
            snapshot = case["stacked"][stage]
            snapshot["discounts"] = {"coupon": 100}
            snapshot["net"] = 2900
        check_evidence(case)

    def test_flags_benefit_that_survives_disqualifying_removal(self):
        case = example("quantity")
        case["removal"]["cart"]["discounts"] = {"offer": 500}
        case["removal"]["cart"]["net"] -= 500
        with self.assertRaisesRegex(ValueError, "survived"):
            check_evidence(case)

    def test_flags_changed_unit_price_after_removal(self):
        case = example("quantity")
        cart = case["removal"]["cart"]
        cart["lines"][0]["unit"] = 1300
        cart["net"] = 2600
        with self.assertRaisesRegex(ValueError, "removal:.*planned"):
            check_evidence(case)

    def test_flags_unexpected_discount_after_removal(self):
        case = example("quantity")
        cart = case["removal"]["cart"]
        cart["discounts"] = {"coupon": 100}
        cart["net"] = 1900
        with self.assertRaisesRegex(ValueError, "removal:.*planned"):
            check_evidence(case)

    def test_checks_planned_price_and_discount_changes_after_removal(self):
        case = example("quantity")
        for key in ("cart", "expected_cart"):
            cart = case["removal"][key]
            cart["lines"][0]["unit"] = 1300
            cart["discounts"] = {"coupon": 100}
            cart["net"] = 2500
        check_evidence(case)

    def test_missing_planned_cart_after_removal_never_passes(self):
        case = example("quantity")
        del case["removal"]["expected_cart"]
        with self.assertRaisesRegex(KeyError, "expected_cart"):
            check_evidence(case)

    def test_flags_discount_changes_in_cancelled_order(self):
        for policy in ("restock", "no_restock"):
            with self.subTest(policy=policy):
                case = example("fixed-kit")
                order = case["cancellation"][policy]["order"]
                order["discounts"] = {"offer": 400, "coupon": 100}
                with self.assertRaisesRegex(ValueError, f"{policy}:.*order"):
                    check_evidence(case)

    def test_flags_wrong_variant_with_equal_price(self):
        case = example("mixed-combo")
        case["single"]["order"]["lines"][0]["variant"] = "shirt-red"
        with self.assertRaisesRegex(ValueError, "order differs"):
            check_evidence(case)

    def test_flags_stock_change_for_unselected_variant(self):
        case = example("fixed-kit")
        case["cancellation"]["restock"]["after_sale"]["shirt-red"] -= 1
        with self.assertRaisesRegex(ValueError, "stock change"):
            check_evidence(case)

    def test_flags_old_sale_restored_to_new_kit_composition(self):
        case = example("fixed-kit")
        actual = case["cancellation"]["restock"]["after_cancel"]
        actual["shirt-red"] += 2
        actual["shirt-blue"] -= 2
        with self.assertRaisesRegex(ValueError, "requested restoration"):
            check_evidence(case)

    def test_flags_unrequested_stock_restoration(self):
        case = example("quantity")
        run = case["cancellation"]["no_restock"]
        run["after_cancel"] = run["before"].copy()
        with self.assertRaisesRegex(ValueError, "requested restoration"):
            check_evidence(case)

    def test_missing_order_never_passes(self):
        case = example("quantity")
        del case["single"]["order"]
        with self.assertRaisesRegex(KeyError, "order"):
            check_evidence(case)


if __name__ == "__main__":
    unittest.main()
