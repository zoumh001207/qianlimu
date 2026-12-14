"""状态采样只使用虚构容器和计数。测试不依赖 Docker 或真实网络。"""
import contextlib
from datetime import datetime, timedelta, timezone
from io import StringIO
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

if sys.platform == "linux":
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
    import status

ADDRESS = "192.0.2.19"
ROWS = (f"UNCONN 0 0 {ADDRESS}:13478 0.0.0.0:* uid:1 ino:1 sk:2\n"
        f"UNCONN 0 0 {ADDRESS}:28111 0.0.0.0:* uid:1 ino:2 sk:9\n"
        f"UNCONN 0 0 {ADDRESS}:28112 0.0.0.0:* uid:1 ino:3 sk:4\n")
SERVICES = {"signal": ("internal-only-signal", 110, 0, False),
            "relay": ("internal-only-relay", 111, 0, False)}
NOW = datetime(2026, 12, 1, tzinfo=timezone.utc)


@unittest.skipUnless(sys.platform == "linux", "生产采样器只在 Linux 服务器上运行")
class StatusTests(unittest.TestCase):
    def report(self, busy=5, days=30, bind=ADDRESS, services=None):
        return status.summary(bind, services or SERVICES, busy, 10, {k: 0 for k in status.FIELDS},
                              NOW + timedelta(days=days), NOW)

    def test_ignore_other_socket_owners_and_count_ports_once(self):
        self.assertEqual(status.count_ports(ROWS * 2, {"1", "2"}, ADDRESS), 1)
        self.assertEqual(status.count_ports(ROWS, {"1"}, ADDRESS), 0)

    def test_reject_missing_baseline_or_foreign_ip(self):
        for rows, owned in [(ROWS, {"2"}), (ROWS.replace(ADDRESS, "192.0.2.20"), {"1"}),
                            (ROWS.replace("28111", "28165"), {"1", "2"}),
                            (ROWS.replace("ino:2", "pid:2"), {"1"}), ("", {"1"})]:
            with self.assertRaises(RuntimeError):
                status.count_ports(rows, owned, ADDRESS)

    def test_validate_only_owned_running_services(self):
        with patch.object(status.ops, "owned_containers", return_value=["a", "b"]), \
                patch.object(status.ops, "run") as run:
            run.side_effect = ["signal running 125 0 false healthy", "relay running 301 0 false none"]
            current = status.inspect_services()
            self.assertEqual(set(current), {"signal", "relay"})
            for call in run.call_args_list:
                self.assertEqual(call.args[:3], ("docker", "inspect", "--format"))
                for forbidden in ("Env", "Password", "Health.Log", "NetworkSettings"):
                    self.assertNotIn(forbidden, call.args[3])

    def test_bad_service_state_fails_closed(self):
        with patch.object(status.ops, "owned_containers", return_value=["a", "b"]), \
                patch.object(status.ops, "run") as run:
            for line in ["signal running 1 0 false healthy", "private running 400 0 false healthy",
                         "signal restarting 125 0 false healthy", "signal running 123 0 false none",
                         "signal running 144 0 false unhealthy", "relay running 301 0 false none"]:
                run.side_effect = [line, "relay running 301 0 false none"]
                with self.assertRaises(RuntimeError):
                    status.inspect_services()

    def test_statistic_whitelist_and_bad_values(self):
        good = {key: 2 for key in status.FIELDS}
        self.assertEqual(status.counts(json.dumps({**good, "debug":"private"})), good)
        for value in (None, True, -1, 4.25, "2", 2**31):
            with self.assertRaises(RuntimeError):
                status.counts(json.dumps({**good, status.FIELDS[0]: value}))

    def test_report_does_not_expose_identifiers(self):
        good = self.report(bind="127.0.0.1")
        self.assertEqual(good["status"], "ok")
        self.assertEqual(good["binding"], "private")
        report = json.dumps(good)
        for item in ("internal-only", "127.0.0.1", ADDRESS, "pid"):
            self.assertNotIn(item, report)

    def test_expiry_restart_and_quota_thresholds(self):
        self.assertEqual(self.report(7, 30)["warnings"], [])
        self.assertEqual(self.report(8, 29)["warnings"], ["relay_capacity", "renew_certificate"])
        for restart, oom in [(1, False), (0, True)]:
            svc = {**SERVICES, "relay": ("internal-only", 119, restart, oom)}
            self.assertEqual(self.report(services=svc)["warnings"], ["container_restart"])

    def test_json_failure_never_logs_private_errors(self):
        with patch.object(status, "collect", side_effect=RuntimeError("private-value")), \
                patch.object(sys, "argv", ["status.py", "--json"]), \
                contextlib.redirect_stdout(StringIO()) as out:
            self.assertEqual(status.main(), 1)
        self.assertEqual(json.loads(out.getvalue()), {"status": "unknown"})

    def test_warning_exit_code_is_distinct(self):
        for occupied, expected in [(0, 0), (8, 2), (10, 2)]:
            with patch.object(status, "collect", return_value=self.report(busy=occupied)), \
                    patch.object(sys, "argv", ["status.py"]), \
                    contextlib.redirect_stdout(StringIO()) as out:
                self.assertEqual(status.main(), expected)
                self.assertIn("中继占用端口", out.getvalue())


if __name__ == "__main__":
    unittest.main()
