"""Deployment preflight and health-rollback contract for the PAPER host script.

These tests check the script text and its syntax. They do not run Docker, so
they cannot prove a live rollback. Live behaviour is verified on the host.
"""
import pathlib
import subprocess
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
RUN_PAPER = ROOT / "infra/ec2-paper/run_paper.sh"


class RuntimePreflightContract(unittest.TestCase):
    def setUp(self):
        self.text = RUN_PAPER.read_text()

    def test_script_is_valid_bash(self):
        subprocess.run(["bash", "-n", str(RUN_PAPER)], check=True)

    def test_preflight_runs_before_backup_and_container_changes(self):
        preflight = self.text.index("stage=PREFLIGHT")
        backup = self.text.index("stage=DATABASE_BACKUP")
        start = self.text.index("stage=COMPOSE_START")
        self.assertLess(preflight, backup)
        self.assertLess(preflight, start)

    def test_mandatory_runtime_keys_are_all_checked(self):
        for key in (
            "POSTGRES_PASSWORD",
            "APP_API_KEY",
            "RELEASE_SHA",
            "ANGELONE_CLIENT_MAC_ADDRESS",
            "MINTTICK_LIVE_EQUITY_DISPATCH_ENABLED",
        ):
            self.assertIn(key, self.text)
        self.assertIn('test -n "$value"', self.text)

    def test_angel_one_mac_must_be_a_valid_nonzero_address(self):
        self.assertIn("mac_value", self.text)
        self.assertIn("00:00:00:00:00:00", self.text)

    def test_previous_release_is_captured_before_compose_start(self):
        capture = self.text.index("prev_sha=")
        start = self.text.index("stage=COMPOSE_START")
        self.assertLess(capture, start)

    def test_failed_health_gate_restores_previous_release(self):
        self.assertIn("rollback_release()", self.text)
        self.assertIn('RELEASE_SHA=$prev_sha', self.text)
        self.assertIn("gate_health()", self.text)
        for label in (
            "Postgres-backed Java API",
            "Flutter Web static",
            "Flutter Web backend proxy",
            "Lambda-only private API bridge",
        ):
            self.assertIn(f'gate_health "{label}"', self.text)
        self.assertNotIn('wait_health "Postgres-backed Java API"', self.text.split("stage=API_HEALTH", 1)[1])

    def test_rollback_refuses_without_a_recorded_or_present_previous_release(self):
        self.assertIn("No previous release recorded", self.text)
        self.assertIn("Previous release images are not present", self.text)

    def test_failed_gate_still_fails_the_deployment(self):
        # gate_health returns non-zero after a rollback attempt, so set -e ends the run.
        self.assertIn("rollback_release || true", self.text)
        self.assertIn("return 1", self.text)


if __name__ == "__main__":
    unittest.main()
