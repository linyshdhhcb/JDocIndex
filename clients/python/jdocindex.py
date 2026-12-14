"""JDocIndex HTTP client. Python 3.9+, standard library only."""
from http.client import HTTPConnection, HTTPSConnection
import json
from urllib.parse import quote, urlsplit
from uuid import UUID


class APIError(Exception):
    """A non-2xx response. Transport errors use the standard HTTP/OS exceptions."""

    def __init__(self, status: int, code: str):
        self.status = status
        self.code = code
        super().__init__(f"JDocIndex HTTP {status}: {code}")


def _header(value: str) -> str:
    if not value.strip() or not value.isascii() or not value.isprintable() or value != value.strip():
        raise ValueError("Headers must be nonempty printable ASCII without outer whitespace")
    return value


def _job(job_id: str) -> str:
    return "/v1/jobs/" + str(UUID(str(job_id)))


class Client:
    """Use a trusted origin. Credentials are never forwarded to redirects or environment proxies."""

    def __init__(self, base_url: str, token: str, timeout: float = 65, *, collection=None, max_response_bytes=16 << 20):
        if type(max_response_bytes) is not int or not 1 <= max_response_bytes <= 256 << 20:
            raise ValueError("invalid response budget")
        self._max_response_bytes = max_response_bytes
        url = urlsplit(base_url)
        if (url.scheme not in ("http", "https") or not url.hostname or url.username is not None
                or url.query or url.fragment or url.path not in ("", "/")):
            raise ValueError("Expected an HTTP(S) origin without credentials, query or path")
        self._connect = HTTPSConnection if url.scheme == "https" else HTTPConnection
        self._host = url.hostname
        self._port = url.port
        self._token = _header(token)
        self._timeout = timeout
        self._collection = _header(collection) if collection is not None else None

    def _request(self, method, path, body=None, headers=None):
        fields = {name: _header(value) for name, value in (headers or {}).items()}
        if path != "/health":
            if self._collection:
                if fields.get("X-Collection", self._collection) != self._collection:
                    raise ValueError("collection mismatch")
                fields["X-Collection"] = self._collection
            fields["Authorization"] = "Bearer " + self._token
        if isinstance(body, dict):
            body = json.dumps(body, ensure_ascii=False).encode("utf-8")
            fields["Content-Type"] = "application/json"
        elif body is not None:
            fields["Content-Type"] = "application/octet-stream"
        connection = self._connect(self._host, self._port, timeout=self._timeout)
        try:
            connection.request(method, path, body, fields)
            response = connection.getresponse()
            if not 200 <= response.status < 300:
                try:
                    payload = json.loads(response.read(8192))
                    code = payload.get("errorCode") if isinstance(payload, dict) else None
                except ValueError:
                    code = None
                raise APIError(response.status, code or "HTTP_ERROR")
            limit = self._max_response_bytes
            data = response.read(limit + 1)
            if len(data) > limit:
                raise OSError("response too large")
            return json.loads(data)
        finally:
            connection.close()

    def health(self) -> dict:
        return self._request("GET", "/health")

    def create_collection(self, name: str) -> dict:
        return self._request("POST", "/v1/collections", {"name": name})

    def submit(self, collection: str, source_key: str, filename: str, content: bytes, request_id: str) -> dict:
        """Return ACCEPTED with jobId or UNCHANGED with jobId=None."""
        if not isinstance(content, bytes):
            raise TypeError("content must be bytes")
        return self._request("POST", "/v1/index-jobs", content, {
            "X-Collection": collection, "X-Source-Key": source_key,
            "X-Filename": filename, "Idempotency-Key": request_id,
        })

    def get_job(self, job_id: str) -> dict:
        return self._request("GET", _job(job_id))

    def review(self, job_id: str, decision: str, report_hash: str, actor: str,
               request_id: str, reason: str = "") -> dict:
        body = {"decision": decision, "reportHash": report_hash, "actor": actor}
        if reason:
            body["reason"] = reason
        return self._request("POST", _job(job_id) + "/review", body, {"Idempotency-Key": request_id})

    def cancel(self, job_id: str) -> dict:
        return self._request("POST", _job(job_id) + "/cancel")

    def retry(self, job_id: str, request_id: str) -> dict:
        return self._request("POST", _job(job_id) + "/retry", headers={"Idempotency-Key": request_id})

    def search(self, collection: str, query: str, limit: int = 5) -> list[dict]:
        return self._request("POST", "/v1/search", {"collection": collection, "query": query, "limit": limit},
                             {"X-Collection": collection})

    def delete_source(self, collection: str, source_key: str, request_id: str) -> dict:
        return self._request("DELETE", "/v1/sources/" + quote(source_key, safe=""),
                             headers={"X-Collection": collection, "Idempotency-Key": request_id})
