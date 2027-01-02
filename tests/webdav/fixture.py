from http.server import HTTPServer, BaseHTTPRequestHandler
import ssl, base64
from pathlib import Path
data = {}
class Dav(BaseHTTPRequestHandler):
    def check(self):
        assert self.path.startswith('/media/')
        assert self.headers.get('Authorization') == 'Basic '+base64.b64encode(b'test:fixture').decode()
    def reply(self, code, content=b''):
        self.send_response(code)
        self.send_header('Content-Length',str(len(content)))
        self.send_header('Connection','close')
        self.end_headers()
        if self.command!='HEAD': self.wfile.write(content)
    def do_PROPFIND(self):
        self.check()
        if self.path == '/media/partial/':
            self.rfile.read(int(self.headers['Content-Length']))
            self.reply(207, b'<d:multistatus xmlns:d="DAV:"><d:response><d:href>/media/partial/</d:href>'
                       b'<d:status>HTTP/1.1 507 Insufficient Storage</d:status></d:response></d:multistatus>')
            return
        assert self.path == '/media/'
        assert self.headers.get('Depth') == '1'
        assert b'propfind' in self.rfile.read(int(self.headers['Content-Length']))
        content=''.join(f'<d:response><d:href>{name}</d:href><d:propstat><d:prop><d:getcontentlength>{len(data[name])}</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>' for name in data)
        self.reply(207, ('<d:multistatus xmlns:d="DAV:">'+content+'</d:multistatus>').encode())
    def do_HEAD(self):
        self.check()
        if self.path in data: self.reply(200,data[self.path])
        else: self.reply(404)
    def do_GET(self):
        self.do_HEAD()
    def do_PUT(self):
        self.check()
        assert self.headers.get('If-None-Match') == '*'
        assert self.headers.get('Transfer-Encoding') == 'chunked'
        assert self.path not in data
        chunks=[]
        while True:
            n=int(self.rfile.readline().strip(),16)
            if not n: break
            chunks.append(self.rfile.read(n))
            assert self.rfile.readline()==b'\r\n'
        data[self.path]=b''.join(chunks)
        self.reply(201)
context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain('tls.crt','tls.key')
srv=HTTPServer(('127.0.0.1',0),Dav)
srv.socket=context.wrap_socket(srv.socket,server_side=True)
Path('port').write_text(str(srv.server_port))
srv.serve_forever()
