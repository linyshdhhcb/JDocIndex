import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
import unittest

from jdocindex import APIError, Client


class ClientTest(unittest.TestCase):
    def setUp(self):
        self.calls = []
        calls = self.calls

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                data = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                calls.append((self.command, self.path, self.headers, data))
                error = self.path.endswith("/retry")
                self.send_response(400 if error else 200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                if self.path == "/health" and len(calls) == 2 and calls[0][1] == "/health":
                    self.wfile.write(b" " * (16 * 1024 * 1024 + 1))
                    return
                self.wfile.write(b'{"errorCode":"INVALID_REQUEST"}' if error else b'{}')

            do_POST = do_GET
            do_DELETE = do_GET

            def log_message(self, *args):
                pass

        server = HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(server.server_close)
        Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        self.client = Client(f"http://127.0.0.1:{server.server_port}", "test")

    def test_custom_limit(self):
        self.client._max_response_bytes = 1
        with self.assertRaisesRegex(OSError, "response too large"):
            self.client.health()
        with self.assertRaises(ValueError):
            Client("http://127.0.0.1", "token", max_response_bytes=0)

    def test_budget(self):
        self.client.health()
        with self.assertRaisesRegex(OSError, "response too large"):
            self.client.health()

    def test_routes(self):
        c = self.client
        job = "160420e5-dd1c-4eaf-8eb6-069b459062d7"
        c.health()
        c.create_collection("docs")
        c.submit("docs", "p/a+b", "valve.txt", b"\x00\xff", "new")
        c.get_job(job)
        c.review(job, "REJECT", "a" * 64, "test", "decision", "bad file")
        c.cancel(job)
        with self.assertRaises(APIError) as error:
            c.retry(job, "r")
        self.assertEqual((400, "INVALID_REQUEST"), (error.exception.status, error.exception.code))
        c.search("docs", "阀门")
        c.delete_source("docs", "p/a+b", "del")
        base = "/v1/jobs/" + job
        self.assertEqual([(method, path) for method, path, *_ in self.calls], [
            ("GET", "/health"), ("POST", "/v1/collections"), ("POST", "/v1/index-jobs"),
            ("GET", base), ("POST", base + "/review"), ("POST", base + "/cancel"),
            ("POST", base + "/retry"), ("POST", "/v1/search"), ("DELETE", "/v1/sources/p%2Fa%2Bb")])
        self.assertNotIn("Authorization", self.calls[0][2])
        for _, _, headers, _ in self.calls[1:]:
            self.assertEqual(headers["Authorization"], "Bearer test")
        self.assertEqual(b"\x00\xff", self.calls[2][3])
        self.assertEqual("new", self.calls[2][2]["Idempotency-Key"])
        self.assertEqual("bad file", json.loads(self.calls[4][3])["reason"])
        self.assertEqual("阀门", json.loads(self.calls[7][3])["query"])


if __name__ == "__main__":
    unittest.main()
