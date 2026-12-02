"""Consistency tests for the MintTick strategy manifest (run from the repo root).

    python3 -I -m unittest scripts/tests/test_strategy_manifest.py
"""
import importlib.util
import json
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("build_strategy_manifest", ROOT / "scripts/build_strategy_manifest.py")
bsm = importlib.util.module_from_spec(_spec)
sys.modules["build_strategy_manifest"] = bsm
_spec.loader.exec_module(bsm)


class StrategyManifestTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = bsm.build()

    def test_catalog_has_232_unique_templates_across_20_families(self):
        templates = self.manifest["templates"]
        ids = [t["id"] for t in templates]
        self.assertEqual(len(ids), 232)
        self.assertEqual(len(set(ids)), 232)
        self.assertEqual(ids, [f"STR-{i:03d}" for i in range(1, 233)])
        self.assertEqual(len(self.manifest["catalog"]["family_declared_counts"]), 20)

    def test_swing_142_reproduces_as_family_tag_count_not_eligibility(self):
        recon = self.manifest["swing_142_reconciliation"]
        self.assertEqual(recon["swing_tag_templates"], 142)
        self.assertEqual(recon["intraday_tag_templates"], 135)
        self.assertEqual(recon["union_intraday_or_swing"], 159)
        self.assertEqual(recon["overlap_intraday_and_swing"], 118)
        self.assertEqual(135 + 142 - 118, 159)

    def test_every_implementation_resolves_to_a_source_file_in_checkout(self):
        for impl in self.manifest["implementations"]:
            self.assertTrue(impl["source_present_in_checkout"], impl["code"])

    def test_mapped_implementations_point_to_existing_catalog_ids_once_per_horizon(self):
        seen = set()
        for impl in self.manifest["implementations"]:
            if impl["catalog_id"] is None:
                self.assertEqual(impl["mapping"], "UNMAPPED")
                continue
            key = (impl["catalog_id"], impl["horizon"])
            self.assertNotIn(key, seen, f"duplicate mapping {key}")
            seen.add(key)
            self.assertIn(impl["mapping"], {"EXACT", "NEAR", "SPEC_PROPOSED"})

    def test_no_template_is_marked_data_ready_backtested_or_paper_verified(self):
        # v1 records no real-data run; these claims must stay false until evidence is attached.
        overall = self.manifest["overall"]
        self.assertEqual(overall["data_ready_ids"], 0)
        self.assertEqual(overall["backtested_ids"], 0)
        self.assertEqual(overall["paper_verified_ids"], 0)
        for t in self.manifest["templates"]:
            for state in t["readiness_by_horizon"].values():
                self.assertFalse(state["data_ready"])
                self.assertFalse(state["backtested"])
                self.assertFalse(state["paper_verified"])

    def test_unimplemented_templates_have_a_named_blocker(self):
        for t in self.manifest["templates"]:
            for tag, state in t["readiness_by_horizon"].items():
                if not state["implemented"]:
                    self.assertTrue(state["blocker"], f"{t['id']} {tag} has no blocker")

    def test_implemented_counts_match_declared_mapping(self):
        self.assertEqual(self.manifest["horizon_counts"]["INTRADAY"]["implemented_mapped_templates"], 5)
        self.assertEqual(self.manifest["horizon_counts"]["SWING"]["implemented_mapped_templates"], 18)
        self.assertEqual(self.manifest["horizon_counts"]["F&O"]["implemented_mapped_templates"], 8)
        self.assertEqual(self.manifest["horizon_counts"]["F&O"]["evaluator_verified_by_audit_templates"], 3)
        self.assertEqual(self.manifest["overall"]["implemented_catalog_ids_distinct"], 32)
        self.assertEqual(sorted(self.manifest["overall"]["executable_unmapped_to_catalog"]),
                         ["NEWS_IMPACT_V1", "SWING_GOLDEN_REGIME_PULLBACK_V1"])

    def test_swing_accounting_covers_every_tagged_template_exactly_once(self):
        acct = self.manifest["swing_accounting"]
        self.assertEqual(acct["tagged_templates"], 142)
        self.assertEqual(sum(acct["by_disposition"].values()), 142)
        self.assertEqual(acct["by_disposition"]["STANDALONE_EVALUATOR"], 18)
        self.assertEqual(acct["by_disposition"]["SHARED_CONTROL_PENDING"], 12)

    def test_committed_manifest_matches_generator_output(self):
        committed = json.loads((ROOT / "docs/strategies/minttick-strategy-manifest.v1.json").read_text(encoding="utf-8"))
        self.assertEqual(committed, json.loads(json.dumps(self.manifest)))


if __name__ == "__main__":
    unittest.main()
