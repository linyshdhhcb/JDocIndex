"""Compare a Dify dataset retrieval with the packaged RagConsumer fixture. Python 3.10+."""
import argparse
import json
import math
import os
from urllib import error, parse, request
from uuid import UUID


class NoRedirect(request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def endpoint(value):
    parts = parse.urlsplit(value)
    local = parts.hostname in ("127.0.0.1", "::1", "localhost")
    if (not parts.hostname or parts.username is not None or parts.query or parts.fragment
            or not (parts.scheme == "https" or (local and parts.scheme == "http"))):
        raise ValueError("Use an HTTPS or HTTP loopback base URL without secrets, query, or fragment")
    return value.rstrip("/")


def post(base, route, token, payload):
    if not token or not token.isascii() or not token.isprintable() or token.strip() != token:
        raise ValueError("Invalid credential")
    url = endpoint(base) + route
    handlers = [NoRedirect()]
    if parse.urlsplit(url).hostname in ("127.0.0.1", "::1", "localhost"):
        handlers.append(request.ProxyHandler({}))
    client = request.build_opener(*handlers)
    req = request.Request(url, json.dumps(payload).encode(), {
        "Authorization": "Bearer " + token, "Content-Type": "application/json",
    })
    try:
        with client.open(req, timeout=30) as response:
            if response.status != 200:
                raise RuntimeError(f"Unexpected HTTP status {response.status}")
            data = response.read(1_048_577)
    except error.HTTPError as exc:
        exc.close()
        raise RuntimeError(f"Retrieval HTTP {exc.code}") from None
    if len(data) > 1_048_576:
        raise ValueError("Retrieval response too large")
    return json.loads(data)


def check_record(result):
    records = result.get("records") if isinstance(result, dict) else None
    if not isinstance(records, list) or len(records) != 1 or not isinstance(records[0], dict):
        raise ValueError("Expected exactly one hit")
    hit = records[0]
    text, score, meta = hit.get("content"), hit.get("score"), hit.get("metadata")
    if not isinstance(text, str) or "001.50 bar" not in text or hit.get("title") != "example.txt":
        raise ValueError("Unexpected title or content")
    if type(score) not in (int, float) or not 0.5 <= score <= 1:
        raise ValueError("Expected a normalized, thresholded score")
    if not isinstance(meta, dict) or type(meta.get("revision")) is not int or meta["revision"] != 1:
        raise ValueError("Unexpected source revision")
    start, end = meta.get("start"), meta.get("end")
    if (type(start) is not int or type(end) is not int or start < 0 or end <= start
            or end - start != len(text.encode("utf-16-le")) // 2):
        raise ValueError("Invalid source offsets")
    return UUID(str(meta.get("chunk_id"))), start, end, text, score


def check_direct(base, token):
    if len(token) < 32:
        raise ValueError("Use a dedicated DIFY_KEY of at least 32 characters")
    probe = post(base, "/retrieval", token, {
        "knowledge_id": "", "query": "", "retrieval_setting": {"top_k": 1, "score_threshold": 0.0},
    })
    if not isinstance(probe, dict) or probe.get("records") != []:
        raise ValueError("Registration probe returned data")
    return check_record(post(base, "/retrieval", token, {
        "knowledge_id": "manual", "query": "bar",
        "retrieval_setting": {"top_k": 1, "score_threshold": 0.5},
    }))


def check_deployment(expected, base, dataset, token, *, console=False, session=None):
    operation = "external-hit-testing" if console else "retrieve"
    route = f"/datasets/{UUID(dataset)}/{operation}"
    payload = {
        "query": "bar",
        "external_retrieval_model": {"top_k": 1, "score_threshold": 0.5, "score_threshold_enabled": True,
                                     "reranking_enable": False},
    }
    result = session(route.lstrip("/"), payload) if session else post(base, route, token, payload)
    actual = check_record(result)
    if actual[:-1] != expected[:-1] or not math.isclose(actual[-1], expected[-1], abs_tol=1e-6):
        raise RuntimeError("Dify and direct retrieval returned different evidence")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--console", action="store_true", help="Use Dify console external knowledge hit testing")
    mode.add_argument("--direct-only", action="store_true", help="Test the Java provider only")
    args = parser.parse_args()
    direct = check_direct(os.environ["JDOCINDEX_DIFY_ENDPOINT"], os.environ["DIFY_KEY"])
    if args.direct_only:
        print("Provider passed. Dify application was not tested.")
        return
    if args.console:
        check_deployment(direct, os.environ["DIFY_CONSOLE_BASE"], os.environ["DIFY_DATASET_ID"],
                         os.environ["DIFY_CONSOLE_TOKEN"], console=True)
    else:
        check_deployment(direct, os.environ["DIFY_DATASET_API_BASE"], os.environ["DIFY_DATASET_ID"],
                         os.environ["DIFY_DATASET_API_KEY"])
    print("Dify application and Java provider returned the same chunk, content, revision, spans and score")


if __name__ == "__main__":
    main()
