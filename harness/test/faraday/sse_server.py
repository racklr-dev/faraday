#!/usr/bin/env python3
"""Deterministic SSE fixture for faraday's llm streaming tests.

argv[1] = port, argv[2] = path to a JSON spec:
  {"status": 401, "body": {...}}   -> a plain JSON error response
  {"frames": [{...}, "__DONE__"]}  -> an SSE stream; the string "__DONE__"
                                        emits `data: [DONE]`
"""
import http.server, json, sys, time

spec_path = sys.argv[2]
with open(spec_path) as f:
    spec = json.load(f)

class H(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        self.rfile.read(int(self.headers.get('Content-Length', 0)))
        if 'status' in spec:
            self.send_response(spec['status'])
            self.send_header('Content-Type', 'application/json')
            self.end_headers()
            self.wfile.write(json.dumps(spec.get('body', {})).encode())
        else:
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.end_headers()
            for frame in spec.get('frames', []):
                if frame == '__DONE__':
                    self.wfile.write(b'data: [DONE]' + bytes([10, 10]))
                else:
                    self.wfile.write(b'data: ' + json.dumps(frame).encode() + bytes([10, 10]))
                self.wfile.flush()
                time.sleep(0.01)

    def log_message(self, *args):
        pass

http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), H).serve_forever()
