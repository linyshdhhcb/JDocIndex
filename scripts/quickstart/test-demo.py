"""Guard the demo's automated approval and cleanup boundaries."""
import hashlib
import io
import json
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

import demo


class DemoTest(unittest.TestCase):
    def check_flow(self, sample=demo.SAMPLE, markdown=demo.SAMPLE, corrupt=False,
                   ref="document-17e7881f-ccb6-459e-886d-c021fb7e0921"):
        report = json.dumps({"inputSha256": hashlib.sha256(sample).hexdigest()}).encode()
        job = {"businessStatus": "REVIEW_REQUIRED", "artifactRef": ref,
               "qualityReportSha256": hashlib.sha256(report).hexdigest()}
        artifacts = {"quality-report.json": report + (b" " if corrupt else b""), "document.md": markdown}
        responses = [(200, {"status": "UP"}), (401, {}), (202, {"jobId": "test"}), (200, job),
                     (200, {}), (200, {"businessStatus": "PUBLISHED"}),
                     (200, [{"sourceKey": "pump", "content": demo.SAMPLE.decode()}])]
        with patch("demo.http.client.HTTPConnection") as conn, redirect_stdout(io.StringIO()):
            self.http = conn.return_value
            self.http.getresponse.side_effect = [self.response(*pair) for pair in responses]
            demo.check_api(8080, "test", lambda folder, name: artifacts[name])

    @staticmethod
    def response(status, body):
        response = io.BytesIO(json.dumps(body).encode())
        response.status = status
        return response

    def approvals(self):
        return [call for call in self.http.request.call_args_list if call.args[1].endswith("/review")]

    def test_compose_commands(self):
        plugin = ("docker", "compose")
        standalone = ("docker-compose",)
        for expected, versions in ((plugin, [b"v2.32.4"]), (plugin, [b"5.0.0"]),
                                   (standalone, [b"", b"2.32.4-desktop.1"]),
                                   (None, [b"", b"1.29.2"])):
            with self.subTest(expected=expected), patch("demo.subprocess.run") as run:
                run.side_effect = [subprocess.CompletedProcess([], 0 if v else 1, v) for v in versions]
                demo.compose_command.cache_clear()
                if expected:
                    self.assertEqual(expected, demo.compose_command())
                else:
                    with self.assertRaises(RuntimeError):
                        demo.compose_command()
                self.assertEqual(len(versions), run.call_count)
        demo.compose_command.cache_clear()

    def test_verified_sample(self):
        self.check_flow(markdown=demo.SAMPLE + b"\n")
        self.assertEqual(1, len(self.approvals()))

    def test_refuse_unverified_artifacts_before_post(self):
        for change in ({"sample": b"other"}, {"corrupt": True},
                       {"markdown": demo.SAMPLE + b" extra"}, {"ref": "../other"}):
            with self.subTest(change=change):
                with self.assertRaises(RuntimeError):
                    self.check_flow(**change)
                self.assertFalse(self.approvals())

    def test_database_cleanup_only_after_successful_create(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict(demo.os.environ, PGPASSWORD="test"):
            release = Path(temp)
            (release / "lib").mkdir()
            (release / "platform.json").touch()
            error = subprocess.CalledProcessError(1, "test")
            for results in ([error], [None, error, None]):
                with self.subTest(results=results), patch("demo.subprocess.run", side_effect=results) as run:
                    with self.assertRaises(subprocess.CalledProcessError):
                        demo.local_demo(release)
                    commands = [call.args[0] for call in run.call_args_list]
                    database = commands[0][-1]
                    self.assertRegex(database, r"^jdi_demo_[a-f0-9]{32}$")
                    self.assertEqual(("createdb", "-w", database), commands[0])
                    if len(results) == 1:
                        self.assertEqual(1, len(commands))
                    else:
                        self.assertEqual(("dropdb", "-w", "--force", database), commands[-1])


if __name__ == "__main__":
    unittest.main()
