package br.tvphilips;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/** Servidor HTTP mínimo que entrega um único arquivo, e só para a TV. */
final class MediaServer {
    interface Source {
        /** Abre a mídia já posicionada em offset. */
        InputStream open(long offset) throws IOException;
    }

    private final ServerSocket socket;
    private final String allowedIp, path, mime;
    private final Source source;
    private final long size;

    MediaServer(String allowedIp, String path, String mime, long size, Source source) throws IOException {
        this.allowedIp = allowedIp;
        this.path = path;
        this.mime = mime;
        this.size = size;
        this.source = source;
        socket = new ServerSocket(0);
        thread(new Runnable() { public void run() { accept(); } });
    }

    int port() { return socket.getLocalPort(); }

    void close() { try { socket.close(); } catch (IOException ignored) { } }

    static String features(String mime) {
        return mime.startsWith("image/") ? "DLNA.ORG_OP=01;DLNA.ORG_FLAGS=00f00000000000000000000000000000"
                : "DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    }

    private static void thread(Runnable r) {
        Thread t = new Thread(r, "media");
        t.setDaemon(true);
        t.start();
    }

    private void accept() {
        while (!socket.isClosed()) {
            final Socket c;
            try { c = socket.accept(); } catch (IOException e) { continue; }
            thread(new Runnable() { public void run() {
                try { serve(c); } catch (IOException ignored) { /* a TV fecha a conexão ao avançar ou parar */ }
                finally { try { c.close(); } catch (IOException ignored) { } }
            } });
        }
    }

    private void serve(Socket c) throws IOException {
        if (!c.getInetAddress().getHostAddress().equals(allowedIp)) return;
        c.setSoTimeout(15000);
        InputStream in = new BufferedInputStream(c.getInputStream());
        OutputStream out = c.getOutputStream();
        String[] req = line(in).split(" ");
        String range = null;
        for (String h; (h = line(in)).length() > 0; )
            if (h.regionMatches(true, 0, "Range:", 0, 6)) range = h.substring(6).trim();

        if (req.length < 2 || !req[1].equals(path)) { head(out, "404 Not Found", "Content-Length: 0\r\n"); return; }
        boolean isHead = req[0].equals("HEAD");
        if (!isHead && !req[0].equals("GET")) { head(out, "405 Method Not Allowed", "Content-Length: 0\r\n"); return; }

        long[] r = range == null ? null : range(range, size);
        if (r != null && r[0] > r[1]) {
            head(out, "416 Range Not Satisfiable", "Content-Range: bytes */" + size + "\r\nContent-Length: 0\r\n");
            return;
        }
        long start = r == null ? 0 : r[0], left = (r == null ? size : r[1] + 1) - start;
        InputStream media = isHead ? null : source.open(start);
        try {
            head(out, r == null ? "200 OK" : "206 Partial Content",
                    "Content-Type: " + mime + "\r\nContent-Length: " + left + "\r\nAccept-Ranges: bytes\r\n"
                    + (r == null ? "" : "Content-Range: bytes " + r[0] + "-" + r[1] + "/" + size + "\r\n")
                    + "transferMode.dlna.org: " + (mime.startsWith("image/") ? "Interactive" : "Streaming")
                    + "\r\ncontentFeatures.dlna.org: " + features(mime) + "\r\n");
            if (isHead) return;
            byte[] b = new byte[64 * 1024];
            for (int n; left > 0 && (n = media.read(b, 0, (int) Math.min(b.length, left))) > 0; left -= n) out.write(b, 0, n);
            out.flush();
        } finally { if (media != null) media.close(); }
    }

    /** Faixa pedida; null = ignorar o cabeçalho; início maior que o fim = impossível atender. */
    static long[] range(String h, long size) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("bytes=(\\d{0,18})-(\\d{0,18})").matcher(h);
        if (!m.matches() || (m.group(1).length() == 0 && m.group(2).length() == 0)) return null;
        if (m.group(1).length() == 0) {
            long n = Long.parseLong(m.group(2));
            return n == 0 ? new long[] { 1, 0 } : new long[] { Math.max(0, size - n), size - 1 };
        }
        long a = Long.parseLong(m.group(1));
        long b = m.group(2).length() == 0 ? Long.MAX_VALUE : Long.parseLong(m.group(2));
        if (b < a) return null;
        return a >= size ? new long[] { 1, 0 } : new long[] { a, Math.min(b, size - 1) };
    }

    private static void head(OutputStream o, String status, String headers) throws IOException {
        o.write(("HTTP/1.1 " + status + "\r\n" + headers + "Connection: close\r\n\r\n").getBytes("UTF-8"));
        o.flush();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0) throw new IOException("fim inesperado");
            if (s.length() > 8192) throw new IOException("cabecalho grande demais");
            if (c != '\r') s.append((char) c);
        }
        return s.toString();
    }
}
