#!/usr/bin/env python3
"""
Servidor local de casting DLNA para a Philips (NetTV).
Serve o controle web + seus arquivos de midia, e manda o comando de reproducao
para o renderizador DLNA (DMR) da TV. So biblioteca padrao.

Uso:
    python philips-cast.py [pasta-com-midia] [ip-da-tv]

Sem pasta, serve a atual. Sem IP, procura a TV na rede. Depois abra:
    http://localhost:8099        (no PC)
    http://<IP-do-PC>:8099       (no celular, mesma Wi-Fi)
"""
import sys, os, re, socket, json, html, mimetypes, threading, webbrowser, urllib.request, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DMR_PORT    = 2870


def find_tv(timeout=4):
    """IP da TV via SSDP (so responde com o DMR ligado, que o envio exige de qualquer forma)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    q = ('M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 1\r\n'
         'ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n').encode()
    try:
        # todas as interfaces: a padrao pode ser um adaptador virtual, sem a TV
        for ip in socket.gethostbyname_ex(socket.gethostname())[2]:
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(ip))
            for _ in range(3):
                try:
                    s.sendto(q, ("239.255.255.250", 1900))
                except OSError:
                    break
        while True:
            data, addr = s.recvfrom(2048)
            if re.search(rb":%d/dmr\.xml" % DMR_PORT, data):
                return addr[0]
    except OSError:
        return None
    finally:
        s.close()


TV_IP = sys.argv[2] if len(sys.argv) > 2 else find_tv()
if not TV_IP:
    sys.exit("[ERRO] TV nao encontrada. Ligue a TV e o DMR, ou informe o IP: python philips-cast.py PASTA IP")

# shortcut: caminho e versao fixos do AVTransport; se outro modelo recusar, ler do dmr.xml como faz o Tv.java
AVT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:3"
AVT_CONTROL = f"http://{TV_IP}:{DMR_PORT}/control/AVTransport"
SERVE_PORT  = 8099

MEDIA_DIR = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else os.getcwd()
HTML_PAGE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "philips-remote.html")

VIDEO_EXT = {".mp4", ".m4v", ".mov", ".mkv", ".avi", ".ts"}
IMAGE_EXT = {".jpg", ".jpeg", ".png", ".gif", ".bmp"}
AUDIO_EXT = {".mp3", ".m4a", ".aac", ".wav", ".flac"}
MEDIA_EXT = VIDEO_EXT | IMAGE_EXT | AUDIO_EXT


def lan_ip():
    """IP deste PC na LAN (o que a TV vai usar pra buscar o arquivo)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((TV_IP, 80))
        return s.getsockname()[0]
    finally:
        s.close()


PC_IP = lan_ip()


def soap(action, body):
    env = (
        '<?xml version="1.0" encoding="utf-8"?>'
        '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
        's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
        f'<s:Body><u:{action} xmlns:u="{AVT_SERVICE}">{body}</u:{action}></s:Body>'
        '</s:Envelope>'
    ).encode("utf-8")
    req = urllib.request.Request(AVT_CONTROL, data=env, headers={
        "Content-Type": 'text/xml; charset="utf-8"',
        "SOAPAction": f'"{AVT_SERVICE}#{action}"',
    })
    return urllib.request.urlopen(req, timeout=6).read()


def didl(name, url):
    ext = os.path.splitext(name)[1].lower()
    if ext in IMAGE_EXT:
        cls = "object.item.imageItem.photo"
        mime = mimetypes.guess_type(name)[0] or "image/jpeg"
    elif ext in AUDIO_EXT:
        cls = "object.item.audioItem.musicTrack"
        mime = mimetypes.guess_type(name)[0] or "audio/mpeg"
    else:
        cls = "object.item.videoItem"
        mime = mimetypes.guess_type(name)[0] or "video/mp4"
    proto = f"http-get:*:{mime}:DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000"
    return (
        '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" '
        'xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">'
        '<item id="0" parentID="-1" restricted="1">'
        f'<dc:title>{html.escape(name)}</dc:title>'
        f'<upnp:class>{cls}</upnp:class>'
        f'<res protocolInfo="{html.escape(proto)}">{html.escape(url)}</res>'
        '</item></DIDL-Lite>'
    )


def cast(name):
    name = os.path.basename(name)
    if not os.path.isfile(os.path.join(MEDIA_DIR, name)):
        raise FileNotFoundError(f"arquivo nao esta na pasta servida: {name}")
    url = f"http://{PC_IP}:{SERVE_PORT}/media/{urllib.parse.quote(name)}"
    meta = didl(name, url)
    soap("SetAVTransportURI",
         f'<InstanceID>0</InstanceID>'
         f'<CurrentURI>{html.escape(url)}</CurrentURI>'
         f'<CurrentURIMetaData>{html.escape(meta)}</CurrentURIMetaData>')
    soap("Play", '<InstanceID>0</InstanceID><Speed>1</Speed>')


AVT_ACTIONS = {
    "play":  ("Play",  '<InstanceID>0</InstanceID><Speed>1</Speed>'),
    "pause": ("Pause", '<InstanceID>0</InstanceID>'),
    "stop":  ("Stop",  '<InstanceID>0</InstanceID>'),
}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _json(self, code, obj):
        data = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def do_HEAD(self):
        p = urllib.parse.urlparse(self.path).path
        if p.startswith("/media/"):
            self.serve_file(urllib.parse.unquote(p[len("/media/"):]))
        else:
            self.send_response(200); self.end_headers()

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        p = u.path
        if p in ("/", "/index.html"):
            self.serve_page()
        elif p == "/list":
            files = sorted(f for f in os.listdir(MEDIA_DIR)
                           if os.path.splitext(f)[1].lower() in MEDIA_EXT
                           and os.path.isfile(os.path.join(MEDIA_DIR, f)))
            self._json(200, files)
        elif p.startswith("/media/"):
            self.serve_file(urllib.parse.unquote(p[len("/media/"):]))
        elif p == "/cast":
            q = urllib.parse.parse_qs(u.query).get("f", [""])[0]
            try:
                cast(q)
                self._json(200, {"ok": True, "file": q})
            except Exception as e:
                self._json(500, {"ok": False, "error": str(e)})
        elif p.strip("/") in AVT_ACTIONS:
            action, body = AVT_ACTIONS[p.strip("/")]
            try:
                soap(action, body)
                self._json(200, {"ok": True})
            except Exception as e:
                self._json(500, {"ok": False, "error": str(e)})
        else:
            self.send_error(404)

    def serve_page(self):
        try:
            with open(HTML_PAGE, "rb") as f:
                data = f.read().replace(b'id="ip" value=""', b'id="ip" value="%s"' % html.escape(TV_IP).encode())
        except FileNotFoundError:
            self.send_error(404, "philips-remote.html nao encontrado ao lado do script")
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def serve_file(self, name):
        # evita path traversal: so o nome do arquivo, dentro de MEDIA_DIR
        name = os.path.basename(name)
        path = os.path.join(MEDIA_DIR, name)
        if not os.path.isfile(path):
            self.send_error(404)
            return
        size = os.path.getsize(path)
        ctype = mimetypes.guess_type(path)[0] or "application/octet-stream"
        start, end, status = 0, size - 1, 200
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            s, _, e = rng[6:].partition("-")
            if s:
                start = int(s)
            if e:
                end = int(e)
            end = min(end, size - 1)
            status = 206
        length = end - start + 1
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(length))
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("transferMode.dlna.org", "Streaming")
        self.send_header("contentFeatures.dlna.org",
                         "DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000")
        self.end_headers()
        if self.command == "HEAD":
            return
        with open(path, "rb") as f:
            f.seek(start)
            remaining = length
            while remaining > 0:
                chunk = f.read(min(65536, remaining))
                if not chunk:
                    break
                try:
                    self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError):
                    break
                remaining -= len(chunk)


def startup_check():
    if not os.path.isdir(MEDIA_DIR):
        sys.exit(f"[ERRO] pasta de midia nao existe: {MEDIA_DIR}")
    try:
        urllib.request.urlopen(f"http://{TV_IP}:{DMR_PORT}/dmr.xml", timeout=4).read()
    except Exception as e:
        print(f"[AVISO] nao alcancei o DLNA da TV ({TV_IP}:{DMR_PORT}): {e}")
        print("        Ligue a TV (fora do standby) e confirme o DMR ligado.")


if __name__ == "__main__":
    startup_check()
    print(f"Pasta de midia : {MEDIA_DIR}")
    print(f"Controle web   : http://{PC_IP}:{SERVE_PORT}   (ou http://localhost:{SERVE_PORT})")
    print(f"TV (DLNA)      : {AVT_CONTROL}")
    print("Feche esta janela (ou Ctrl+C) para parar o servidor.")
    threading.Timer(1.0, lambda: webbrowser.open(f"http://localhost:{SERVE_PORT}")).start()
    try:
        ThreadingHTTPServer(("0.0.0.0", SERVE_PORT), Handler).serve_forever()
    except KeyboardInterrupt:
        print("\nServidor parado.")
