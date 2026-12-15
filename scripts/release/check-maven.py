"""Exercise the public Maven coordinates from outside the source reactor (Python 3.11+)."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import sys
import xml.etree.ElementTree as ET

from central import GROUP, ROOT, read, write

ARTIFACTS = ("jdocindex-sdk", "jdocindex-client", "jdocindex-http-spring-boot-starter",
             "jdocindex-spring-boot-starter")


def verify(url, version, work, flags, server, client_jvms):
    if url != "central" and not url.startswith(("https://", "file:///")):
        raise ValueError("Expected central, a file URI or an HTTPS Maven repository")
    demo = ROOT / "examples/spring-boot"
    shutil.copytree(demo / "src", work / "src")
    pom = read(demo / "pom.xml")
    dep = pom.find("dependencies/dependency")
    dep.find("groupId").text = GROUP
    dep.find("version").text = version
    if pom.find("repositories") is not None:
        raise ValueError("The published example must work without additional repositories")
    if url != "central":
        repo = ET.SubElement(ET.SubElement(pom, "repositories"), "repository")
        ET.SubElement(repo, "id").text = "jdocindex-staging"
        ET.SubElement(repo, "url").text = url
        ET.SubElement(ET.SubElement(repo, "releases"), "checksumPolicy").text = "fail"
        ET.SubElement(ET.SubElement(repo, "snapshots"), "enabled").text = "false"
    for name in ARTIFACTS:
        dep.find("artifactId").text = name
        write(pom, work / "pom.xml")
        cp = work / (name + ".cp")
        goals = ["org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath",
                 "-Dmdep.outputFile=" + str(cp)]
        if name == ARTIFACTS[-1]:
            goals.append("package")
        subprocess.run([shutil.which("mvn") or "mvn", "-B", "-ntp", *flags, *goals], cwd=work, check=True)
        jars = cp.read_text().strip().split(os.pathsep)
        if not any(Path(file).name == f"{name}-{version}.jar" for file in jars):
            raise ValueError("Published artifact was not resolved")
        for file in jars:
            jar = Path(file).name
            if jar.startswith("docindex-") or ("starter" not in name and jar.startswith("spring-")):
                raise ValueError("Unexpected dependency: " + jar)
            if name in ARTIFACTS[1:3] and jar.startswith(("xberg-", "jdocindex-sdk-")):
                raise ValueError("Native runtime leaked into the HTTP client")
        if name == "jdocindex-sdk":
            subprocess.run(["java", "-cp", os.pathsep.join(jars), str(ROOT / "examples/consumer/Consumer.java"),
                            str(ROOT / "examples/consumer/example.txt"), "plain"], cwd=work, check=True)
            result, = (work / "plain").rglob("document.md")
            if "001.50 bar" not in result.read_text(encoding="utf8"):
                raise ValueError("Plain SDK processing failed")
        if server and name != "jdocindex-sdk":
            env = os.environ.copy()
            env.pop("JDI_LIVE_SOURCE", None)
            if "starter" in name:
                env["JDI_LIVE_SOURCE"] = str(ROOT / "integrations/spring-boot-starter/LiveSpring.java")
            # Every JVM runs against a new database so idempotency keys cannot mask failures.
            for jvm in client_jvms if name in ARTIFACTS[1:3] and client_jvms else ["java"]:
                subprocess.run([sys.executable, str(ROOT / "clients/java/check.py"), server, os.pathsep.join(jars), jvm],
                               env=env, cwd=work, check=True, timeout=240)
    jar = work / "target/jdocindex-demo-1.jar"
    for sample, key, query in [("examples/consumer/example.txt", "pump", "pressure"),
                               ("benchmarks/evaluation/zh.pdf", "pdf", "pdf")]:
        result = subprocess.run(["java", "-jar", str(jar), str(ROOT / sample), key, "1", query],
                                cwd=work, check=True, stdout=subprocess.PIPE, timeout=180)
        if b"Review " not in result.stdout or (key == "pump" and b"001.50 bar" not in result.stdout):
            raise ValueError("Packaged Spring application did not process " + sample)
    print("Verified four single-dependency consumers and Boot JAR with text and PDF")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--client-java", action="append", help="Java executable for remote-only clients (repeatable)")
    parser.add_argument("--server-cp", help="Absolute JDK 25 server classpath including H2 for real HTTP tests")
    parser.add_argument("repository", help="central for Maven defaults, or a staged repository URI")
    parser.add_argument("version")
    parser.add_argument("maven", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="jdi-consumer-") as temp:
        verify(args.repository, args.version, Path(temp), args.maven, args.server_cp, args.client_java)
