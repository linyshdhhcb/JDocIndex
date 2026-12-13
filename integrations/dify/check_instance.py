"""Register a disposable external dataset on local Docker Desktop and compare its evidence."""
import base64
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import time
from urllib import error, parse, request
import uuid

from check_deployment import NoRedirect, check_deployment, check_direct

HERE = Path(__file__).resolve().parent


def register(base, provider_port, key, expected):
    cookies = CookieJar()
    client = request.build_opener(NoRedirect(), request.ProxyHandler({}), request.HTTPCookieProcessor(cookies))
    headers = {"Content-Type": "application/json"}

    def call(route, payload=None):
        data = None if payload is None else json.dumps(payload).encode()
        req = request.Request(base + "/" + route, data, headers)
        with client.open(req, timeout=45) as response:
            return json.loads(response.read(1_048_576))

    deadline = time.monotonic() + 240
    while True:
        try:
            status = call("setup")
            break
        except (error.URLError, ConnectionError, TimeoutError):
            if time.monotonic() >= deadline:
                raise TimeoutError("Dify setup endpoint did not become ready") from None
            time.sleep(2)
    if status.get("step") != "not_started":
        raise RuntimeError("Expected a fresh Dify installation")
    account = {"email": "fixture@example.com", "password": secrets.token_hex(16) + "Aa1"}
    call("setup", dict(account, name="Fixture"))
    call("login", dict(account, password=base64.b64encode(account["password"].encode()).decode("ascii")))
    headers["X-CSRF-Token"] = next(cookie.value for cookie in cookies if cookie.name == "csrf_token")
    api = call("datasets/external-knowledge-api", {
        "name": "JDocIndex", "settings": {"endpoint": f"http://host.docker.internal:{provider_port}", "api_key": key},
    })
    dataset = call("datasets/external", {
        "name": "Manual", "external_knowledge_api_id": api["id"], "external_knowledge_id": "manual",
        "external_retrieval_model": {"top_k": 1, "score_threshold": 0.5, "score_threshold_enabled": True,
                                     "reranking_enable": False},
    })
    check_deployment(expected, base, dataset["id"], None, console=True, session=call)
    api_key = call("datasets/api-keys", {})["token"]
    check_deployment(expected, base.removesuffix("/console/api") + "/v1", dataset["id"], api_key)
    print("Unmodified Dify 1.21.0 /v1 dataset retrieval passed")


def main():
    endpoint = os.environ["JDOCINDEX_DIFY_ENDPOINT"]
    url = parse.urlsplit(endpoint)
    if url.scheme != "http" or url.hostname != "127.0.0.1" or not url.port or url.path not in ("", "/"):
        raise ValueError("Expected a loopback HTTP fixture with an explicit port")
    key = os.environ["DIFY_KEY"]
    expected = check_direct(endpoint, key)
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith(("COMPOSE_", "DIFY_"))}
    env.update(JDI_DB_PASSWORD=secrets.token_hex(24), JDI_SECRET=secrets.token_hex(32))
    compose = ["docker", "compose"]
    if subprocess.run(compose + ["version"], capture_output=True).returncode:
        compose = [shutil.which("docker-compose") or "docker-compose"]
    project = "jdi-dify-" + uuid.uuid4().hex

    files = ["-f", str(HERE / "compose.yaml")]

    def run(*args, timeout=180):
        return subprocess.run([*compose, "-p", project, *files, *args],
                              cwd=HERE, env=env, check=True, timeout=timeout, stdout=subprocess.PIPE,
                              text=True).stdout.strip()

    try:
        run("up", "-d", timeout=1800)
        address = run("port", "api", "5001")
        host, port = address.split(":")
        if host != "127.0.0.1" or not port.isdecimal():
            raise RuntimeError("Expected a loopback-only Dify port")
        register(f"http://{address}/console/api", url.port, key, expected)
    finally:
        run("down", "-v")
    print("Dify 1.21.0 registration, external retrieval, evidence comparison and cleanup passed")


if __name__ == "__main__":
    main()
