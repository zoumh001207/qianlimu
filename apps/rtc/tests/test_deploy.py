"""在临时工作目录和模拟 Docker 上覆盖撤回、恢复和部署隔离，不访问生产服务。"""
from contextlib import chdir
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import call, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
if sys.platform == "linux":
    import manage as ops

IP = "8.8.8.8"
LOOP = "127.0.0.1"


@unittest.skipUnless(sys.platform == "linux", "服务端需要 Linux 文件锁")
class DeploymentTests(unittest.TestCase):
    def setUp(self):
        self.temp = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(chdir(self.temp))

    def mock(self, name, **kwargs):
        return self.enterContext(patch.object(ops, name, **kwargs))

    def watch(self):
        self.records = []
        for fn in ("stop_owned", "available", "start", "configure", "verify_files", "probe"):
            self.mock(fn, side_effect=lambda *args, key=fn: self.records.append((key, *args)))

    def test_revoke_stops_public_even_when_loopback_busy(self):
        self.watch()
        ops.available.side_effect = RuntimeError("冲突")
        with self.assertRaisesRegex(RuntimeError, "冲突"):
            ops.switch(IP, IP, LOOP)
        self.assertEqual(self.records, [("stop_owned",), ("configure", IP, LOOP), ("verify_files", IP, LOOP)])
        ops.available.assert_called_once_with(LOOP)
        ops.start.assert_not_called()

    def test_revoke_cannot_restart_on_invalid_cert(self):
        self.watch()
        ops.verify_files.side_effect = RuntimeError("过期")
        with self.assertRaisesRegex(RuntimeError, "过期"):
            ops.switch(IP, IP, LOOP)
        self.assertEqual(self.records, [("stop_owned",), ("configure", IP, LOOP)])
        ops.start.assert_not_called()

    def test_revoke_stops_failed_loopback(self):
        self.watch()
        ops.start.side_effect = RuntimeError("服务异常")
        with self.assertRaisesRegex(RuntimeError, "服务异常"):
            ops.switch(IP, IP, LOOP)
        self.assertEqual(ops.stop_owned.call_count, 2)
        ops.start.assert_called_once_with(IP, LOOP)

    def test_rollout_fails_before_switching_if_private_probe_fails(self):
        self.watch()
        ops.probe.side_effect = RuntimeError("预检异常")
        with self.assertRaisesRegex(RuntimeError, "预检异常"):
            ops.switch(IP, LOOP, IP)
        self.assertEqual(self.records, [("available", IP)])
        ops.configure.assert_not_called()
        ops.stop_owned.assert_not_called()

    def test_public_failure_rolls_back_to_verified_loopback(self):
        self.watch()
        ops.start.side_effect = [RuntimeError("上线失败"), None]
        with self.assertRaisesRegex(RuntimeError, "上线失败"):
            ops.switch(IP, LOOP, IP)
        self.assertEqual(ops.start.call_args_list, [call(IP, IP), call(IP, LOOP)])
        self.assertEqual(self.records[-3:], [("stop_owned",), ("configure", IP, LOOP), ("verify_files", IP, LOOP)])

    def test_failed_rollback_stops_all_owned_services(self):
        self.watch()
        ops.start.side_effect = [RuntimeError("上线失败"), RuntimeError("回退失败")]
        with self.assertRaisesRegex(RuntimeError, "上线失败"):
            ops.switch(IP, LOOP, IP)
        self.assertEqual(self.records[-1], ("stop_owned",))
        self.assertEqual(ops.stop_owned.call_count, 2)

    def test_identical_mode_does_not_replace_running_services(self):
        self.watch()
        for bind in (LOOP, IP):
            ops.switch(IP, bind, bind)
        self.assertEqual(self.records, [("probe", IP, LOOP), ("probe", IP, IP)])

    def test_reject_unrelated_bind(self):
        self.watch()
        with self.assertRaises(RuntimeError):
            ops.switch(IP, LOOP, "0.0.0.0")
        self.assertFalse(self.records)

    def test_resume_does_not_publish_without_confirmation(self):
        self.watch()
        for confirmation in (None, "0.0.0.0", LOOP):
            with self.assertRaises(RuntimeError):
                ops.resume(IP, IP, confirmation)
        self.assertFalse(self.records)

    def test_resume_requires_stopped_services(self):
        self.watch()
        self.mock("owned_containers", return_value=["b" * 64])
        self.mock("run", return_value="true\n")
        with self.assertRaises(RuntimeError):
            ops.resume(IP, IP, IP)
        self.assertFalse(self.records)

    def test_private_resume_and_error_recovery(self):
        self.watch()
        self.mock("owned_containers", return_value=[])
        ops.resume(IP, LOOP, None)
        self.assertEqual(self.records, [("available", LOOP), ("start", IP, LOOP)])
        ops.start.side_effect = RuntimeError("错误")
        with self.assertRaises(RuntimeError):
            ops.resume(IP, IP, IP)
        ops.stop_owned.assert_called_once_with()

    def test_only_owned_container_ids_can_be_stopped(self):
        runner = self.mock("run")
        labels = {"com.docker.compose.project.working_dir": str(ops.BASE),
                  "com.docker.compose.service": "signal"}
        cid = "0" * 64
        runner.side_effect = [cid, json.dumps(labels), ""]
        ops.stop_owned()
        runner.assert_called_with("docker", "stop", "--time", "25", cid, timeout=75)
        for key, value in [("com.docker.compose.project.working_dir", "/opt/another"),
                           ("com.docker.compose.service", "database")]:
            runner.reset_mock()
            runner.side_effect = [cid, json.dumps({**labels, key: value})]
            with self.assertRaises(RuntimeError):
                ops.stop_owned()
            self.assertEqual(runner.call_count, 2)

    def test_invalid_container_id_rejected_before_docker_stop(self):
        self.mock("run", return_value="--bad")
        with self.assertRaises(RuntimeError):
            ops.stop_owned()
        self.assertEqual(ops.run.call_count, 1)

    def test_bind_file_is_strict_and_local_ip_required(self):
        bind = Path("bind.env")
        for address, target in [(LOOP, LOOP), (IP, "0.0.0.0"), (IP, "8.8.4.4"), ("10.1.2.3", LOOP)]:
            bind.write_text(f"QLM_SERVER={address}\nQLM_BIND={target}\n")
            with self.assertRaises(RuntimeError):
                ops.current()
        bind.write_text(f"QLM_SERVER={IP}\nQLM_BIND={LOOP}\n")
        self.assertEqual(ops.current(), (IP, LOOP))
        self.mock("run", return_value="[]")
        with self.assertRaises(RuntimeError):
            ops.check_ip(IP)
        ops.run.return_value = json.dumps([{"addr_info": [{"local": IP, "scope": "global"}]}])
        self.assertEqual(ops.check_ip(IP), IP)

    def test_symlinks_and_unsafe_file_modes_are_rejected(self):
        Path("private").symlink_to(Path("."))
        with self.assertRaises(RuntimeError):
            ops.check_storage()
        Path("private").unlink()
        Path("bind.env").touch(mode=0o644)
        Path("bind.env").chmod(0o644)
        with self.assertRaises(RuntimeError):
            ops.check_storage()

    def test_template_allows_advertised_minimum_without_increasing_egress_budget(self):
        template = (Path(ops.__file__).parent / "turnserver.conf.in").read_text()
        self.assertEqual(ops.relay_limits(template), (6, 10, 600000, 6000000))
        for bad in [template.replace("max-bps=600000", "max-bps=2000000"),
                    template + "\nuser-quota=1\n", template.replace("total-quota=10", "total-quota=0"),
                    template.replace("user-quota=6", "user-quota=11")]:
            with self.assertRaises(RuntimeError):
                ops.relay_limits(bad)

    def test_relay_refresh_must_not_start_a_stopped_deployment(self):
        self.mock("owned_containers", return_value=[])
        self.mock("compose")
        with self.assertRaises(RuntimeError):
            ops.refresh_relay(IP, IP)
        ops.compose.assert_not_called()

    def test_relay_refresh_restores_last_known_configuration(self):
        Path("private").mkdir()
        config = Path("private/turnserver.conf")
        config.write_text("before")
        self.mock("owned_containers", return_value=["a" * 64, "b" * 64])
        self.mock("run", return_value="true")
        self.mock("relay_config", return_value="after")
        self.mock("verify_files")
        self.mock("write_file", side_effect=lambda path, data, group: path.write_text(data))
        self.mock("compose", side_effect=[RuntimeError("启动失败"), None])
        self.mock("probe")
        self.enterContext(patch.object(ops.time, "sleep"))
        with self.assertRaisesRegex(RuntimeError, "启动失败"):
            ops.refresh_relay(IP, IP)
        self.assertEqual(config.read_text(), "before")
        self.assertEqual(ops.compose.call_count, 2)
        for operation in ops.compose.call_args_list:
            self.assertEqual(operation.args[-1], "relay")
            self.assertIn("--no-deps", operation.args)
