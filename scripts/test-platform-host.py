"""Exercise the release host checks without pretending to run another operating system."""
from pathlib import Path
import runpy
import unittest


target = runpy.run_path(str(Path(__file__).resolve().parents[1] / "distribution/check-host.py"))["target"]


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
