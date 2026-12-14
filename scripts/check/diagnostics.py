"""Print only fixed flags. No raw values, paths, host names or free-form error messages."""
import argparse
import re
import subprocess
import json
import os
import sys


def report(env):
    return {"schema": 1, "platform": sys.platform, "configured": {
        key: bool(env.get("DOCINDEX_" + key)) for key in (
            "JDBC_URL", "JDBC_PASSWORD", "DATA_DIR", "HTTP_TOKEN", "METRICS_TOKEN",
            "EMBEDDING_PROVIDER", "OTLP_TRACES_URL", "COLLECTION_CONCURRENCY", "COLLECTION_RPM")}}


def probe(classpath, env):
    """Explicit opt-in only. Doctor can contact the configured model and task database."""
    result = report(env)
    checks = dict(java25=False, database=False, migrated=False, writable=False, model=False,
                  parser=False, languages=False, ready=False)
    result["checks"] = checks
    try:
        proc = subprocess.run(["java", "-cp", classpath, "dev.docindex.cli.DocIndexMain", "doctor"],
                              env=env, capture_output=True, timeout=210)
        doctor = json.loads(proc.stdout)
        database = doctor["postgres"]
        parser = doctor["parser"]
        requested = set(filter(None, re.split(r"[,+ ]+", env.get("DOCINDEX_OCR_LANGUAGES", ""))))
        checks.update(java25=doctor["java"].split(".")[0] == "25", database=database["ready"] is True,
                      migrated=database["migrated"] is True, writable=doctor["directoryWritable"] is True,
                      model=doctor["ollama"]["profile"] is not None, parser=parser["ready"] is True,
                      languages=requested.issubset(parser["ocrLanguages"]))
        checks["ready"] = proc.returncode == 0 and doctor["ready"] and all(
            value for key, value in checks.items() if key != "ready")
    except (OSError, subprocess.TimeoutExpired, ValueError, KeyError, TypeError, AttributeError):
        result["probe_error"] = True
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", help="Explicitly run doctor against the selected deployment")
    args = parser.parse_args()
    data = probe(args.classpath, os.environ) if args.classpath else report(os.environ)
    print(json.dumps(data))
    if args.classpath and not data["checks"]["ready"]:
        sys.exit(1)
