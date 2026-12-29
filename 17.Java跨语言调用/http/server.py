from http.server import BaseHTTPRequestHandler, HTTPServer


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/count":
            self.send_error(404)
            return
        try:
            size = int(self.headers.get("Content-Length", "-1"))
            if not 0 <= size <= 65536:
                self.send_error(400, "Expected 0 to 65536 bytes")
                return
            text = self.rfile.read(size).decode("utf-8")
        except ValueError:
            self.send_error(400, "Invalid length or UTF-8")
            return
        if not text:
            self.send_error(400, "Empty text")
            return
        body = str(len(text)).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    with HTTPServer(("127.0.0.1", 8765), Handler) as server:
        print("Listening on http://127.0.0.1:8765/count", flush=True)
        server.serve_forever()
