"""Build a self-contained Maven repository for JDocIndex consumers. No uploads."""
import argparse
from copy import deepcopy
import hashlib
from pathlib import Path
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
GROUP = "io.github.linyshdhhcb"
DEV = "dev.docindex"
ENTRIES = ["modules/jdocindex-sdk", "clients/java", "integrations/spring-boot-starter",
           "integrations/spring-boot-embedded"]
RENAMES = {"docindex-http-client": "jdocindex-client",
           "docindex-spring-boot-starter": "jdocindex-http-spring-boot-starter"}
NS = "http://maven.apache.org/POM/4.0.0"


def read(path):
    root = ET.parse(path).getroot()
    for node in root.iter():
        node.tag = node.tag.removeprefix("{" + NS + "}")
    return root


def write(pom, path):
    pom.set("xmlns", NS)
    ET.indent(pom, space="    ")
    ET.ElementTree(pom).write(path, encoding="utf-8", xml_declaration=True)


def public_name(artifact):
    return RENAMES.get(artifact, re.sub("^docindex-", "jdocindex-", artifact))


def projects():
    root = read(ROOT / "pom.xml")
    paths = [e.text for e in root.findall("modules/module")] + ENTRIES
    available = {read(ROOT / p / "pom.xml").findtext("artifactId"): ROOT / p for p in paths}
    selected = {}
    pending = [read(ROOT / p / "pom.xml").findtext("artifactId") for p in ENTRIES]
    while pending:
        name = pending.pop()
        if name in selected:
            continue
        selected[name] = folder = available[name]
        for d in read(folder / "pom.xml").findall("dependencies/dependency"):
            if d.findtext("groupId") == DEV and d.findtext("scope") != "test":
                pending.append(d.findtext("artifactId"))
    return selected


def project_pom(parent, original, version):
    """Flatten the parent so Spring consumers never inherit the build's enforcer or profiles."""
    pom = ET.Element("project")
    name = public_name(original.findtext("artifactId"))
    for key, value in [("modelVersion", "4.0.0"), ("groupId", GROUP), ("artifactId", name),
                       ("version", version), ("name", original.findtext("name", name)),
                       ("description", original.findtext("description", parent.findtext("description")))]:
        ET.SubElement(pom, key).text = value
    for key in ("url", "licenses", "developers", "scm"):
        pom.append(deepcopy(parent.find(key)))
    props = ET.SubElement(pom, "properties")
    ET.SubElement(props, "project.build.sourceEncoding").text = "UTF-8"
    ET.SubElement(props, "maven.compiler.release").text = original.findtext(
        "properties/maven.compiler.release", parent.findtext("properties/maven.compiler.release"))
    managed = {(d.findtext("groupId"), d.findtext("artifactId")): d.findtext("version")
               for d in parent.findall("dependencyManagement/dependencies/dependency")}
    deps = ET.SubElement(pom, "dependencies")
    for dep in original.findall("dependencies/dependency"):
        if dep.findtext("scope") == "test":
            continue
        group, artifact = dep.findtext("groupId"), dep.findtext("artifactId")
        if group == DEV:
            dep.find("groupId").text = GROUP
            dep.find("artifactId").text = public_name(artifact)
            dep.find("version").text = version
        elif dep.find("version") is None:
            expr = managed[group, artifact]
            value = parent.findtext("properties/" + expr[2:-1]) if expr.startswith("${") else expr
            ET.SubElement(dep, "version").text = value
        if not dep.findtext("version") or "$" in dep.findtext("version"):
            raise ValueError(f"Unresolved dependency in {name}: {artifact}")
        deps.append(dep)
    plugins = ET.SubElement(ET.SubElement(pom, "build"), "plugins")
    for artifact, pin, goal in [("compiler", "3.15.0", None), ("jar", "3.3.0", None),
                                ("source", "3.3.1", "jar-no-fork"), ("javadoc", "3.12.0", "jar")]:
        plugin = ET.SubElement(plugins, "plugin")
        ET.SubElement(plugin, "artifactId").text = f"maven-{artifact}-plugin"
        ET.SubElement(plugin, "version").text = pin
        if goal:
            execution = ET.SubElement(ET.SubElement(plugin, "executions"), "execution")
            ET.SubElement(ET.SubElement(execution, "goals"), "goal").text = goal
        if artifact == "javadoc":
            config = ET.SubElement(plugin, "configuration")
            ET.SubElement(config, "detectJavaApiLink").text = "false"
            ET.SubElement(config, "doclint").text = "all,-missing"
    return pom


def stage(out, version, args):
    parent = read(ROOT / "pom.xml")
    reactor = ET.fromstring("<project><modelVersion>4.0.0</modelVersion>"
                            f"<groupId>{GROUP}</groupId><artifactId>build-only</artifactId>"
                            f"<version>{version}</version><packaging>pom</packaging><modules/></project>")
    src = out / "reactor"
    src.mkdir(parents=True)
    for name, folder in sorted(projects().items()):
        artifact = public_name(name)
        ET.SubElement(reactor.find("modules"), "module").text = artifact
        target = src / artifact
        target.mkdir()
        # Copy tracked production inputs only, excluding local files and compiled targets.
        paths = subprocess.check_output(["git", "ls-files", "-z", "src/main"], cwd=folder)
        for rel in filter(None, paths.decode().split("\0")):
            dest = target / rel
            dest.parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(folder / rel, dest)
        meta = target / "src/main/resources/META-INF"
        meta.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(ROOT / "LICENSE", meta / "LICENSE")
        write(project_pom(parent, read(folder / "pom.xml"), version), target / "pom.xml")
    write(reactor, src / "pom.xml")
    subprocess.run([shutil.which("mvn") or "mvn", "-B", "-ntp", "-f", str(src / "pom.xml"),
                    *args, "package"], cwd=ROOT, check=True)
    if (out / "repository").exists():
        raise FileExistsError("Use a fresh output directory")
    for module in reactor.findall("modules/module"):
        name = module.text
        dest = out / "repository" / GROUP.replace(".", "/") / name / version
        dest.mkdir(parents=True)
        prefix = f"{name}-{version}"
        shutil.copyfile(src / name / "pom.xml", dest / (prefix + ".pom"))
        for suffix in (".jar", "-sources.jar", "-javadoc.jar"):
            file = src / name / "target" / (prefix + suffix)
            with ZipFile(file) as archive:
                if archive.testzip() or not any(f.endswith({".jar": ".class", "-sources.jar": ".java",
                                                            "-javadoc.jar": "index.html"}[suffix])
                                                for f in archive.namelist()):
                    raise ValueError(f"Missing or corrupt content in {file}")
            shutil.copyfile(file, dest / file.name)
        for file in list(dest.iterdir()):
            for algo in ("md5", "sha1", "sha256", "sha512"):
                digest = hashlib.new(algo, file.read_bytes()).hexdigest()
                (dest / (file.name + "." + algo)).write_text(digest, encoding="ascii")
    print(f"Staged {len(reactor.find('modules'))} artifacts in {out / 'repository'}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("version")
    parser.add_argument("output", type=Path)
    parser.add_argument("maven", nargs=argparse.REMAINDER, help="Maven flags after --")
    options = parser.parse_args()
    if not re.fullmatch(r"\d+\.\d+\.\d+(-(preview|rc)\.\d+)?", options.version):
        parser.error("Use a release or numbered preview/rc version")
    stage(options.output.resolve(), options.version, options.maven)
