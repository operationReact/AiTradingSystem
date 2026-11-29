"""Offline tests for exact-host private F&O backfill bootstrap. No AWS/Upstox."""
from pathlib import Path
import base64
import gzip
import hashlib
import sys
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[2]/"infra"/"ec2-paper"))
import fno_private_bulk_ops as ops

class BootstrapContractTest(unittest.TestCase):
    def test_fixed_owner_scope_and_explicit_not_a_provider_license(self):
        self.assertEqual(ops.expected_request()["authorization"],"OWNER_APPROVED_PRIVATE_FNO_RESEARCH_2026_11_28")
        request=ops.expected_request()
        self.assertEqual(request["account"],"098859530205")
        self.assertEqual(request["instance_id"],"i-09c01b470fb39b85a")
        self.assertEqual(request["max_provider_gets_per_run"],600)
        self.assertEqual(request["max_months"],12)
        self.assertEqual(request["private_cache_days"],7)
        self.assertIs(request["provider_licence_verified"],False)
        self.assertIs(request["redistribution"],False)
        self.assertIs(request["live_orders"],False)
        self.assertEqual(request["interval"],"day")
    def test_receipt_accepts_only_fixed_counts_and_status(self):
        line=ops.receipt("STARTED",3,70,12)
        self.assertEqual(ops.parse_receipt(line),("STARTED",3,70,12))
        self.assertIsNone(ops.parse_receipt(line+"\n"+line))
        self.assertIsNone(ops.parse_receipt(line+" token-value"))
        self.assertIsNone(ops.parse_receipt(ops.MARKER+"FAKE|0|0|0"))
        with self.assertRaises(ValueError):
            ops.receipt("STARTED",12,3,4)
    def test_complete_cache_marker_is_strict_and_valid(self):
        marker=("FNO_BULK_SMOKE:CACHE_ALREADY_COMPLETE;"
                "complete=276;total=276;rows=4251;calls=0\n")
        self.assertEqual((276,276,4251,0),ops.parse_complete_cache(marker))
        self.assertEqual(("CACHE_ALREADY_COMPLETE",276,276,4251),
            ops.parse_receipt(ops.receipt("CACHE_ALREADY_COMPLETE",276,276,4251)))
        self.assertIsNone(ops.parse_complete_cache(
            marker.replace("calls=0","calls=1")))
        self.assertIsNone(ops.parse_complete_cache(
            marker.replace("complete=276","complete=275")))
        self.assertIsNone(ops.parse_complete_cache(marker+marker))

    def test_smoke_failure_receipt_is_allowlisted_and_redacted(self):
        self.assertEqual("UPSTOX_TOKEN_UNAVAILABLE",
            ops.smoke_failure("FNO_BULK_ERROR:UPSTOX_TOKEN_UNAVAILABLE\n"))
        self.assertEqual("UNCLASSIFIED_SAFE_FAILURE",
            ops.smoke_failure("FNO_BULK_ERROR:/private/token/value\n"))
        self.assertEqual("UNCLASSIFIED_SAFE_FAILURE",
            ops.smoke_failure("FNO_BULK_ERROR:UPSTOX_TOKEN_UNAVAILABLE\n"
                              "FNO_BULK_ERROR:PRIVATE_DB_ERROR\n"))
        self.assertEqual("UPSTOX_TOKEN_UNAVAILABLE",ops.parse_smoke_failure(
            "FNO_BULK_SMOKE_FAILURE:UPSTOX_TOKEN_UNAVAILABLE\n"))
        self.assertEqual("SMOKE_COUNTERS_INVALID",ops.parse_smoke_failure(
            "FNO_BULK_SMOKE_FAILURE:SMOKE_COUNTERS_INVALID\n"))
        self.assertEqual("UNCLASSIFIED_SAFE_FAILURE",ops.parse_smoke_failure(
            "FNO_BULK_SMOKE_FAILURE:/private/token\n"))
        self.assertEqual("SMOKE_NO_VALID_ROWS",ops.smoke_failure(
            "FNO_BULK_SMOKE:NO_VALID_ROWS;complete=0;total=0;rows=0;calls=7\n"))
        self.assertEqual("SMOKE_OUTPUT_MISSING",ops.smoke_failure("", ""))
        self.assertEqual("WORKER_DEPENDENCY_UNAVAILABLE",ops.smoke_failure(
            "", "Traceback (most recent call last):\nModuleNotFoundError: /private/path/token"))
        self.assertEqual("WORKER_SOURCE_INCOMPATIBLE",ops.smoke_failure(
            "", "SyntaxError: /private/path/secret.py"))
        self.assertEqual("WORKER_RUNTIME_EXCEPTION",ops.smoke_failure(
            "", "Traceback (most recent call last):\nRuntimeError: private payload"))
        self.assertEqual("WORKER_RUNTIME_EXCEPTION",ops.smoke_failure(
            "FNO_BULK_ERROR:UNCLASSIFIED_SAFE_FAILURE\n",
            "Traceback (most recent call last):\nRuntimeError: private payload"))
        self.assertEqual("UNCLASSIFIED_SAFE_FAILURE",ops.smoke_failure(
            "FNO_BULK_ERROR:UNCLASSIFIED_SAFE_FAILURE\n", ""))
        self.assertEqual("WORKER_EXCEPTION_RUNTIME_ERROR",ops.smoke_failure(
            "FNO_BULK_ERROR:WORKER_EXCEPTION_RUNTIME_ERROR\n"))
        self.assertEqual("UPSTOX_TOKEN_UNAVAILABLE",ops.parse_smoke_failure(
            "FNO_BULK_SMOKE_FAILURE:UPSTOX_TOKEN_UNAVAILABLE\r\n"))
        self.assertEqual("UPSTOX_TOKEN_UNAVAILABLE",ops.smoke_failure(
            "x"*5000+"\nFNO_BULK_ERROR:UPSTOX_TOKEN_UNAVAILABLE\n"))
    def test_smoke_counter_diagnostic_is_bounded_and_exact(self):
        raw=("FNO_BULK_SMOKE_COUNTERS:complete=0;total=0;rows=4;calls=12\n")
        self.assertEqual((0,0,4,12),ops.parse_smoke_counters(raw))
        self.assertEqual((0,0,4,13),ops.parse_smoke_counters(
            "FNO_BULK_SMOKE_COUNTERS:complete=0;total=0;rows=4;calls=13\n"))
        self.assertEqual((0,0,4,601),ops.parse_smoke_counters(
            "FNO_BULK_SMOKE_COUNTERS:complete=0;total=0;rows=4;calls=601\n"))
        self.assertIsNone(ops.parse_smoke_counters(
            "FNO_BULK_SMOKE_COUNTERS:complete=0;total=0;rows=4;calls=20001\n"))
        self.assertEqual((0,3,0,12),ops.parse_smoke_counters(
            "FNO_BULK_SMOKE:NO_VALID_ROWS;complete=0;total=3;rows=0;calls=12\n"))
        self.assertEqual((0,3,0,12),ops.parse_smoke_counters(
            "x"*12000+"\nFNO_BULK_SMOKE:NO_VALID_ROWS;"
            "complete=0;total=3;rows=0;calls=12\n"))
        self.assertEqual((0,3,0,12),ops.parse_smoke_counters(
            "FNO_BULK_SMOKE:NO_VALID_ROWS;complete=0;total=3;rows=0;calls=12\r\n"))
        self.assertEqual(
            "FNO_BULK_SMOKE_COUNTERS:complete=0;total=3;rows=0;calls=12",
            ops.smoke_counter_marker(
                "FNO_BULK_SMOKE:NO_VALID_ROWS;complete=0;total=3;rows=0;calls=12\n"))
        self.assertIsNone(ops.smoke_counter_marker("provider payload must not escape"))
        self.assertIsNone(ops.parse_smoke_counters(
            "FNO_BULK_SMOKE_COUNTERS:complete=0;total=0;rows=4;calls=12\n"
            "FNO_BULK_SMOKE_COUNTERS:complete=0;total=0;rows=4;calls=12\n"))
    def test_smoke_plan_diagnostic_is_bounded_and_exact(self):
        raw=("FNO_BULK_SMOKE_PLAN:expiries=6;selectedExpiries=3;"
             "futureRows=3;optionRows=240;selectedContracts=36;"
             "plannedJobs=36;discoveryCalls=7\\n")
        self.assertEqual((6,3,3,240,36,36,7),ops.parse_smoke_plan(raw))
        self.assertIn("optionRows=240",ops.smoke_plan_marker(raw))
        self.assertEqual((6,3,3,240,36,36,7),ops.parse_smoke_plan(
            "x"*12000+"\\n"+raw))
        self.assertIsNone(ops.parse_smoke_plan(
            "FNO_BULK_SMOKE_PLAN:expiries=6;selectedExpiries=3;"
            "futureRows=3;optionRows=240;selectedContracts=36;"
            "plannedJobs=36;discoveryCalls=601\\n"))
        self.assertIsNone(ops.smoke_plan_marker("raw contract key must not escape"))

    def test_runner_pins_exact_transitive_worker_modules(self):
        self.assertEqual(ops.PINNED_MODULES,
            ("fno_history_backfill.py", "upstox_fno_backfill_adapters.py"))
        for name in ops.PINNED_MODULES:
            digest,encoded=ops.package_source(name)
            source=gzip.decompress(base64.b64decode(encoded))
            self.assertEqual(hashlib.sha256(source).hexdigest(),digest)
            self.assertIn("sha256sum -c -",ops.stage_source_command(name,digest,encoded))
            self.assertIn("mv -f",ops.stage_source_command(name,digest,encoded))
        with self.assertRaises(ValueError):
            ops.package_source("../../runtime.env")
        with self.assertRaises(ValueError):
            ops.stage_source_command("../../runtime.env","0"*64,"YWJj")
    def test_single_systemd_unit_is_not_broker_order_service(self):
        unit=ops.unit_text()
        self.assertIn("ExecStart=/usr/bin/python3",unit)
        self.assertIn("fno_private_bulk_worker.py run",unit)
        self.assertIn("Restart=on-failure",unit)
        self.assertIn("ReadWritePaths=/opt/aitradingsystem-paper/fno-history",unit)
        self.assertNotIn("placeOrder",unit)
        self.assertNotIn("ExecStart=/bin/bash",unit)
    def test_filesystem_operations_not_performed_during_import(self):
        self.assertEqual(ops._installed_worker_ok(),False if not ops.WORKER.exists() else True)
        self.assertEqual(ops.MARKER,"MINTTICK_FNO_PRIVATE_BULK_START_V1:")

if __name__=="__main__":
    unittest.main()
