"""격리된 벤치마크 JVM이 기록한 최신 표본만 로컬에서 제공한다."""
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
import time

class Metrics(BaseHTTPRequestHandler):
    def do_GET(self):
        path = Path('build/capacity/metrics.csv')
        if self.path != '/metrics' or not path.exists() or time.time()-path.stat().st_mtime>3:
            self.send_error(404)
            return
        row=path.read_text().splitlines()[-1].split(',')
        lines=[]
        for name, value in zip(['rate','second','cpu_percent','active','pending','heap_mib'],row[1:]):
            lines.append(f'sentinel_{name}{{mode="{row[0]}"}} {float(value)}\n')
        self.send_response(200)
        self.send_header('Content-Type','text/plain; version=0.0.4')
        self.end_headers()
        self.wfile.write(''.join(lines).encode())

HTTPServer(('127.0.0.1',19192), Metrics).serve_forever()
