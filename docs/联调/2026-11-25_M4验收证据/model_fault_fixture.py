#!/usr/bin/env python3
"""Loopback test double: never use this to verify successful real inference."""
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import time

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def do_POST(self):
        if self.path not in ('/timeout/api/chat', '/invalid/api/chat'):
            self.send_error(404)
            return
        length = int(self.headers.get('Content-Length', 0))
        if not 0 < length <= 64 * 1024:
            self.send_error(400)
            return
        request = json.loads(self.rfile.read(length))
        schema = request.get('format')
        print(json.dumps({'utc': datetime.now(timezone.utc).isoformat(), 'path': self.path,
                          'boundedRequest': length <= 16 * 1024, 'think': request.get('think'),
                          'formatIsSchema': isinstance(schema, dict),
                          'outputTokenBudget': request.get('options', {}).get('num_predict')}), flush=True)
        if self.path.startswith('/timeout/'):
            time.sleep(67)
            result = {'suggestionId': 'KEEP_LOGGING'}
        else:
            # A real candidate plus extra prose must be rejected as a strict protocol failure.
            result = {'suggestionId': 'KEEP_LOGGING', 'generatedText': '模型说完成率为50%，仅为负例。'}
        body = json.dumps({'message': {'content': json.dumps(result, ensure_ascii=False)},
                           'model': request.get('model')}, ensure_ascii=False).encode()
        try:
            self.send_response(200)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

if __name__ == '__main__':
    with ThreadingHTTPServer(('127.0.0.1', 11436), Handler) as server:
        print('M4 fault fixture listening on 127.0.0.1:11436', flush=True)
        server.serve_forever()
