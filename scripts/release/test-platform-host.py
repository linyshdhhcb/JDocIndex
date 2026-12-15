"""Exercise the release host checks without pretending to run another operating system."""
from pathlib import Path
import runpy
import unittest


target = runpy.run_path(str(Path(__file__).resolve().parents[2] / "distribution/check-host.py"))["target"]
checks = runpy.run_path(str(Path(__file__).with_name("check-platform.py")))


class RagStartupTest(unittest.TestCase):
    def test_early_exit_preserves_parser_failure_without_raw_log(self):
        output = (b'private document\nException in thread "main" java.io.IOException: '
                  b'Parser process exited with a running descendant\r\n'
                  b'\tat dev.docindex.core.parser.ParserProcessRunner.launch(ParserProcessRunner.java:104)\r\n'
                  b'Caused by: java.io.FileNotFoundException: C:/private/key.txt\r\n')
        reason = checks["rag_startup_failure"](output, 1)
        self.assertIn("exit code 1", reason)
        self.assertIn("Parser process exited with a running descendant", reason)
        self.assertIn("ParserProcessRunner.java:104", reason)
        self.assertIn("FileNotFoundException", reason)
        self.assertNotIn("private", reason)

    def test_timeout_and_native_exit_do_not_echo_arbitrary_output(self):
        output = b'Exception in thread "main" java.lang.IllegalArgumentException: DIFY_KEY=secret\n'
        reason = checks["rag_startup_failure"](output, None)
        self.assertIn("startup timeout", reason)
        self.assertIn("IllegalArgumentException", reason)
        self.assertNotIn("secret", reason)
        self.assertIn("exit code 0", checks["rag_startup_failure"](b"", 0))
        self.assertIn("exit code 3221225477", checks["rag_startup_failure"](b"\xff", 3221225477))


class PlatformTest(unittest.TestCase):
    def test_platform_matrix(self):
        self.assertEqual(target("Windows", "amd64", "", ""), "windows-x64")
        self.assertEqual(target("Linux", "amd64", "", "glibc 2.28"), "linux-x64")
        self.assertEqual(target("Linux", "aarch64", "", "glibc 2.36"), "linux-arm64")
        self.assertEqual(target("Darwin", "aarch64", "15.0.1", ""), "macos-arm64")

    def test_no_silent_fallback(self):
        for machine in ("loongarch64", "sw64", "riscv64"):
            with self.assertRaisesRegex(ValueError, "Unsupported"):
                target("Linux", machine, "", "glibc 2.39")
        for libc in ("glibc 2.27", "", "musl 1.2.5"):
            with self.assertRaisesRegex(ValueError, "glibc"):
                target("Linux", "arm64", "", libc)
        with self.assertRaisesRegex(ValueError, "macOS 15"):
            target("Darwin", "arm64", "14.7", "")
        with self.assertRaisesRegex(ValueError, "native JDK"):
            target("Darwin", "x86_64", "15.4", "")


if __name__ == "__main__":
    unittest.main()
