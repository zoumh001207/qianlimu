"""使用自制响应检查公网采样器。测试期间不连接任何端口。"""
import contextlib
from io import StringIO
import json
from pathlib import Path
import socket
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import observe_public as observe
from hold_relay import verdict

REQUEST = bytes.fromhex("000100002112a442") + bytes(range(12))


def message(attrs):
    return b"\x01\x01" + len(attrs).to_bytes(2, "big") + REQUEST[4:] + attrs


def mapping(port=50781, address=b"mask"):
    return b"\x00\x20\x00\x08\x00\x01" + port.to_bytes(2, "big") + address


class ObserveTests(unittest.TestCase):
    def test_ignore_random_source_port_and_handle_padding(self):
        first = observe.mapped_address(message(b"\x80\x22\x00\x01abbb" + mapping()), REQUEST)
        second = observe.mapped_address(message(mapping(1000)), REQUEST)
        self.assertEqual(first, second)
        self.assertEqual(observe.compare_route(first, second), (first, "same"))

    def test_malformed_and_unmatched_replies(self):
        response = message(mapping())
        for raw in [b"", response[:-1], response + b"x", response[:4] + b"z" + response[5:],
                    b"\x01\x11" + response[2:], message(b""), message(b"\0" * 1200),
                    message(mapping() + mapping()), message(mapping()[:-4]), message(b"\x00\x20\x00\x08"),
                    message(mapping()[:5] + b"\x02" + mapping()[6:]), message(b"\0" * 4)]:
            with self.subTest(size=len(raw)), self.assertRaises(ValueError):
                observe.mapped_address(raw, REQUEST)

    def test_timeout_keeps_last_observation(self):
        first, name = observe.compare_route(None, b"a")
        self.assertEqual(name, "initial")
        previous, value = observe.compare_route(first, None)
        self.assertEqual((previous, value), (first, "unknown"))
        self.assertEqual(observe.compare_route(previous, b"b"), (b"b", "changed"))

    def test_hold_fails_on_signal_close_or_async_error(self):
        self.assertEqual(verdict(20, 20, [True, True], 5, 0, 0, {}), (True, True))
        self.assertEqual(verdict(21, 20, [True, True], 15, 0, 1, {}), (True, False))
        self.assertEqual(verdict(21, 20, [True, True], 8, 0, 0, {438: 1}), (True, False))

    def test_hold_requires_both_peers_for_entire_run(self):
        for elapsed, ok, gap, ended in ((19, [1, 1], 5, 0), (20, [1, 0], 5, 0),
                                        (20, [1, 1], 15.1, 0), (20, [1, 1], 5, 1)):
            self.assertEqual(verdict(elapsed, 20, ok, gap, ended, 0, {}), (False, False))

    def test_signal_requires_valid_body_not_only_status(self):
        payload = {"active_connection_count": 3, "recovering_connection_count": 0, "online_device_count": 6}
        observe.check_signal_response(json.dumps({**payload, "debug": "ignore-me"}).encode())
        for item in (b"", b" ", b"<html>ok</html>", b"[]", b"{}", b"\xff", b" " * 4097, b"[" * 1400,
                     *(json.dumps({**payload, "active_connection_count": n}).encode()
                       for n in (None, -1, True, 4.75, "1", 2**31))):
            with self.assertRaises(ValueError):
                observe.check_signal_response(item)

    def test_channel_summary_keeps_failed_probes_separate(self):
        values = ["TimeoutError", 30, 0, "TimeoutError", "OSError", 2, 12, "TimeoutError"]
        self.assertEqual(observe.channel_summary(values),
                         {"ok": 4, "failed": 4, "max_consecutive_failures": 2,
                          "p50_ms": 2, "p95_ms": 30, "max_ms": 30})
        self.assertEqual(observe.channel_summary(list(range(1, 21)))["p95_ms"], 19)
        self.assertEqual(observe.channel_summary([1])["p50_ms"], 1)

    def test_channel_summary_without_success(self):
        self.assertEqual(observe.channel_summary(["TimeoutError", "invalid"]),
                         {"ok": 0, "failed": 2, "max_consecutive_failures": 2,
                          "p50_ms": None, "p95_ms": None, "max_ms": None})

    def test_json_reports_failures_once_per_sample_and_hides_private_values(self):
        data = [
            [(11, None), (7, b"private-ip"), (8, b"private-ip")],
            [(15, None), ("first-private-error", None), ("second-private-error", None)],
            [(10, None), (9, b"second-ip"), (9, b"private-ip")],
        ]
        stream = StringIO()
        with contextlib.ExitStack() as stack:
            stack.enter_context(patch.object(observe, "load_leaf", return_value=("192.0.2.19", b"pem", None)))
            stack.enter_context(patch.object(observe.ssl, "SSLContext"))
            stack.enter_context(patch.object(observe.time, "sleep"))
            pool = stack.enter_context(patch.object(observe, "ThreadPoolExecutor"))
            pool.return_value.__enter__.return_value.map.side_effect = data
            stack.enter_context(contextlib.redirect_stdout(stream))
            self.assertEqual(observe.main(["--cert", "secret-path", "--sha256", "abcd",
                                           "--samples", "3", "--json"]), 1)
        log = stream.getvalue()
        self.assertEqual(len(log.splitlines()), 1)
        report = json.loads(log)
        self.assertEqual((report["status"], report["samples"], report["failures"]), ("incomplete", 3, 1))
        self.assertEqual(report["channels"]["HTTPS"]["ok"], 3)
        self.assertEqual(report["channels"]["UDP"]["failed"], 1)
        self.assertEqual(report["channels"]["TCP"]["failed"], 1)
        self.assertEqual(report["route_changes"], {"UDP": 1, "TCP": 0})
        for forbidden in ("private", "second-ip", "192.0.2.19", "secret-path", "abcd"):
            self.assertNotIn(forbidden, log)

    def test_preflight_failure_does_not_expose_input(self):
        with patch.object(observe, "load_leaf", side_effect=OSError("private file path")), \
                contextlib.redirect_stdout(StringIO()) as stream:
            self.assertEqual(observe.main(["--cert", "unknown", "--sha256", "hidden", "--json"]), 2)
        self.assertEqual(json.loads(stream.getvalue()), {"status": "unknown"})

    def test_log_does_not_include_mapping_or_addresses(self):
        stream = StringIO()
        udp = iter((b"mask", None, b"hide"))
        def elapsed(task):
            if task[0] == observe.tls:
                return 19, None
            if task[2] == socket.SOCK_DGRAM:
                address = next(udp)
                return (4 if address else "TimeoutError"), address
            return 20, b"same_tcp_mask"
        with contextlib.ExitStack() as stack:
            stack.enter_context(patch.object(observe, "load_leaf", return_value=("192.0.2.33", b"abc", None)))
            stack.enter_context(patch.object(observe, "elapsed", side_effect=elapsed))
            stack.enter_context(patch.object(observe.ssl, "SSLContext"))
            stack.enter_context(patch.object(observe.time, "sleep"))
            stack.enter_context(contextlib.redirect_stdout(stream))
            self.assertEqual(observe.monitor("", "", 3), 1)
        log = stream.getvalue()
        self.assertIn("UDP_route=changed TCP_route=same", log)
        self.assertIn("samples=3 failures=1", log)
        for raw in ("mask", "hide", "192.0.2.33"):
            self.assertNotIn(raw, log)


if __name__ == "__main__":
    unittest.main()
