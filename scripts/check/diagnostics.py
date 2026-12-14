"""Print only fixed flags. No raw values, paths, host names or free-form error messages."""
import json
import os
import sys


def report(env):
    return {"schema": 1, "platform": sys.platform, "configured": {
        key: bool(env.get("DOCINDEX_" + key)) for key in (
            "JDBC_URL", "JDBC_PASSWORD", "DATA_DIR", "HTTP_TOKEN", "METRICS_TOKEN",
            "EMBEDDING_PROVIDER", "OTLP_TRACES_URL", "COLLECTION_CONCURRENCY", "COLLECTION_RPM")}}


if __name__ == "__main__":
    print(json.dumps(report(os.environ)))
