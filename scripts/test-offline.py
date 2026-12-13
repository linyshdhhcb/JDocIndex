"""Offline contract tests. The Docker end-to-end test runs separately on Linux."""
import io
import json
import subprocess
import sys
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

import demo
import install_offline as install

prepare = runpy.run_path(str(Path(__file__).with_name("prepare-offline.py")))
TAGS = {k: "jdocindex-offline/" + k + ":fixture" for k in install.SERVICES}
PLATFORM = "linux/amd64"


class DemoDiagnosticsTests(unittest.TestCase):
    def test_gbk_output_preserves_compose_failure(self):
        error = subprocess.CalledProcessError(17, ["compose", "up"])
        stream = io.TextIOWrapper(io.BytesIO(), encoding="gbk", write_through=True)
        self.addCleanup(stream.close)
        calls = []

        def run(command, **options):
            action = command[5]
            calls.append(action)
            if action == "up":
                self.assertIsNone(options["stdout"])
                raise error
            self.assertEqual(options["stdout"], subprocess.PIPE)
            return subprocess.CompletedProcess(command, 0, "\u2819 model unavailable".encode())

        with patch.object(demo, "compose_command", return_value=["compose"]), \
                patch.object(sys, "argv", ["demo.py"]), patch.object(sys, "stderr", stream), \
                patch.object(subprocess, "run", side_effect=run):
            with self.assertRaises(subprocess.CalledProcessError) as failure:
                demo.main()
        self.assertIs(failure.exception, error)
        self.assertIn(b"model unavailable", stream.buffer.getvalue())
        self.assertEqual(calls, ["config", "up", "logs", "down"])


class OfflineTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        services = {name: {"environment": {}, "healthcheck": {}, "build": {"context": "host"},
                           "volumes": [{"type": "bind", "source": "private"}]}
                    for name in (*install.SERVICES, "model-init")}
        self.config = prepare["offline_config"]({"services": services}, TAGS)
        (self.home / "compose.json").write_text(json.dumps(self.config), encoding="utf8")
        for f in ("images.tar", "install.py", "README.md"):
            (self.home / f).write_bytes(b"fixture")
        self.manifest = {"version": 1, "platform": PLATFORM, "model": install.MODEL,
                         "modelDigest": install.DIGEST, "images": {k: {"tag": v, "layers": [k]}
                                                                  for k, v in TAGS.items()}}
        self.seal()

    def seal(self):
        self.manifest["files"] = {n: install.sha(self.home / n) for n in install.FILES}
        (self.home / "manifest.json").write_text(json.dumps(self.manifest), encoding="utf8")

    def test_no_build_no_download_or_host_mount(self):
        encoded = json.dumps(self.config)
        for term in ("build", "private", "model-init", "ollama pull"):
            self.assertNotIn(term, encoded)
        self.assertTrue(self.config["networks"]["backend"]["internal"])
        self.assertIn("127.0.0.1", self.config["services"]["app"]["ports"][0])
        with patch.object(install, "docker", return_value="localhost:8080") as cli, \
                patch.object(install, "engine", return_value=PLATFORM), \
                patch.object(install, "image_layers", side_effect=[[name] for name in install.SERVICES]):
            install.install(self.home, "fixture")
            calls = [c.args for c in cli.call_args_list]
            self.assertEqual(calls[1][:2], ("image", "load"))
            self.assertEqual(calls[2][-4:], ("--no-build", "--pull", "never", "--wait"))

    def test_detects_tamper_before_docker(self):
        (self.home / "images.tar").write_bytes(b"altered")
        with patch.object(install, "docker") as docker, self.assertRaisesRegex(ValueError, "images.tar"):
            install.install(self.home, "fixture")
        docker.assert_not_called()

    def test_missing_files_and_changed_policy(self):
        (self.home / "images.tar").unlink()
        with self.assertRaisesRegex(ValueError, "images.tar"):
            install.verify(self.home)
        (self.home / "images.tar").write_bytes(b"fixture")
        self.config["services"]["ollama"]["pull_policy"] = "always"
        (self.home / "compose.json").write_text(json.dumps(self.config), encoding="utf8")
        self.seal()
        with self.assertRaisesRegex(ValueError, "local image"):
            install.verify(self.home)

    def test_wrong_architecture_never_imports(self):
        with patch.object(install, "engine", return_value="linux/arm64"), patch.object(install, "docker") as docker:
            with self.assertRaisesRegex(ValueError, "engine is"):
                install.install(self.home, "fixture")
            docker.assert_not_called()

    def test_layer_mismatch_never_starts(self):
        with patch.object(install, "engine", return_value=PLATFORM), patch.object(install, "docker") as docker, \
                patch.object(install, "image_layers", return_value=["other"]):
            with self.assertRaisesRegex(ValueError, "layers"):
                install.install(self.home, "fixture")
            self.assertFalse(any("up" in c.args for c in docker.call_args_list))

    def test_portable_install_script_with_fixture_archive(self):
        source = {"services": {k: {"environment": {}, "healthcheck": {}, "image": "fixture/" + k}
                               for k in install.SERVICES}}
        out = self.home / "transfer test"

        def fake_engine(*args, **kwargs):
            if args[0] == "image":
                self.assertEqual(args[:3], ("image", "save", "-o"))
                Path(args[3]).write_bytes(b"fixture archive")
            else:
                return json.dumps(source)

        fn = prepare["prepare"]
        with patch.dict(fn.__globals__, docker=fake_engine, stage_model=lambda *_: None,
                        build=lambda *args: None, image_layers=lambda *_: ["fixture"]):
            fn(out, PLATFORM, self.home)
            with self.assertRaises(FileExistsError):
                fn(out, PLATFORM, self.home)
        self.assertEqual({p.name for p in out.iterdir()}, {*install.FILES, "manifest.json"})
        result = subprocess.run([sys.executable, "install.py", "--verify-only"], cwd=out,
                                capture_output=True, check=True, timeout=30)
        self.assertIn(b"checksums verified", result.stdout)

    def test_only_locked_model_is_copied(self):
        cache = self.home / "models"
        manifest = cache / prepare["MANIFEST"]
        manifest.parent.mkdir(parents=True)
        (cache / "blobs").mkdir()
        data = cache / "blobs/fixture"
        data.write_bytes(b"test model")
        digest = install.sha(data)
        blob = data.rename(cache / "blobs" / ("sha256-" + digest))
        (cache / "id_ed25519").write_bytes(b"must not be copied")
        manifest.write_text(json.dumps({"config": {"digest": "sha256:" + digest, "size": 10}, "layers": []}))
        stage = prepare["stage_model"]
        with self.assertRaisesRegex(ValueError, "manifest"):
            stage(cache, self.home / "invalid")
        with patch.dict(stage.__globals__, DIGEST=install.sha(manifest)):
            stage(cache, self.home / "valid")
            self.assertFalse((self.home / "valid/id_ed25519").exists())
            blob.write_bytes(b"bad!")
            with self.assertRaisesRegex(ValueError, "Corrupt"):
                stage(cache, self.home / "corrupt")


if __name__ == "__main__":
    unittest.main()
