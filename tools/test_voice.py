# SPDX-License-Identifier: GPL-3.0-or-later
import http.client
import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

import voice


class Service(BaseHTTPRequestHandler):
    seen = []

    def log_message(self, *args):
        pass

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        self.seen.append((self.path, dict(self.headers), body))
        busy = len(self.seen) == 1
        self.send_response(429 if busy else 200)
        self.send_header("Retry-After", "0")
        self.end_headers()
        self.wfile.write(b"" if busy else b'{"usage":{"prompt_tokens": 7}}')


class ForwarderTest(unittest.TestCase):
    def test_only_the_word_and_the_model_get_through_and_the_key_stays_here(self):
        service = HTTPServer(("127.0.0.1", 0), Service)
        base = f"http://127.0.0.1:{service.server_port}"
        pace = voice.Pace(10)
        forwarder = voice.Forwarder(0, base, "the-key", "m", "the-word", pace)
        forwarder.spacing = 0
        for server in (service, forwarder):
            threading.Thread(target=server.serve_forever, daemon=True).start()
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)

        def post(path, word, model="m"):
            link = http.client.HTTPConnection("127.0.0.1", forwarder.server_port)
            self.addCleanup(link.close)
            head = {"Authorization": "Bearer " + word}
            link.request("POST", path, json.dumps({"model": model}), head)
            reply = link.getresponse()
            return reply.status, reply.read(), str(reply.headers)

        self.assertEqual(forwarder.server_address[0], "127.0.0.1")
        self.assertEqual(post(voice.CHAT, "wrong")[0], 401)
        self.assertEqual(post(voice.SEARCH, "wrong")[0], 401)
        self.assertEqual(post("/v1/files", "the-word")[0], 404)
        self.assertEqual(post(voice.CHAT, "the-word", "dearer")[0], 403)
        self.assertEqual(Service.seen, [])
        status, body, headers = post(voice.CHAT, "the-word")
        self.assertEqual(status, 200)
        self.assertNotIn("the-key", headers + body.decode())
        path, sent, _ = Service.seen[-1]
        self.assertEqual((path, sent["Authorization"]), (voice.CHAT, "Bearer the-key"))
        entry = forwarder.log[-1]
        self.assertEqual((entry["refused"], entry["prompt_tokens"]), (1, 7))

    def test_never_more_than_the_agreed_requests_a_minute(self):
        now = [0.0]
        pace = voice.Pace(2, lambda: now[0], lambda s: now.__setitem__(0, now[0] + s))
        sent = []
        for _ in range(7):
            pace.wait()
            sent.append(now[0])
        self.assertTrue(all(b - a >= 60 for a, b in zip(sent, sent[2:])), sent)


if __name__ == "__main__":
    unittest.main()
