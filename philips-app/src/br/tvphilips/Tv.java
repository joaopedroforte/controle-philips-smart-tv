package br.tvphilips;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fala com a TV: teclas (JointSpace) e reprodução (DLNA). Java puro, sem Android, para testar no PC. */
final class Tv {
    static final String AVT = "urn:schemas-upnp-org:service:AVTransport:";

    final String ip;
    private String avtUrl, avtType;

    Tv(String ip) { this.ip = ip; }

    // ---- teclas ----

    void key(String key) throws IOException {
        request("http://" + ip + ":1925/1/input/key", "{\"key\":\"" + key + "\"}", "application/json", null);
    }

    // ---- descoberta ----

    /** Procura a TV por SSDP; devolve o IP de quem responder na porta JointSpace, ou null. */
    static String discover(int timeoutMs) throws IOException {
        DatagramSocket s = new DatagramSocket();
        try {
            byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n"
                    + "MX: 1\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n").getBytes("UTF-8");
            InetAddress group = InetAddress.getByName("239.255.255.250");
            for (int i = 0; i < 3; i++) s.send(new DatagramPacket(q, q.length, group, 1900));
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            long end = System.nanoTime() + timeoutMs * 1000000L;
            byte[] buf = new byte[2048];
            while (true) {
                int left = (int) ((end - System.nanoTime()) / 1000000L);
                if (left <= 0) return null;
                s.setSoTimeout(left);
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { return null; }
                String from = p.getAddress().getHostAddress();
                if (seen.add(from) && isPhilips(from)) return from;
            }
        } finally { s.close(); }
    }

    /** Com o DMR desligado a TV não responde ao SSDP: tenta a porta 1925 em toda a sub-rede /24. */
    static String scan(final String localIp) throws InterruptedException {
        final String net = localIp.substring(0, localIp.lastIndexOf('.') + 1);
        final java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(1);
        final java.util.concurrent.atomic.AtomicReference<String> found =
                new java.util.concurrent.atomic.AtomicReference<String>();
        Thread[] pool = new Thread[24];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new Thread() {
                @Override public void run() {
                    int h;
                    while (found.get() == null && (h = next.getAndIncrement()) < 255)
                        if (isPhilips(net + h)) found.compareAndSet(null, net + h);
                }
            };
            pool[i].start();
        }
        for (Thread t : pool) t.join();
        return found.get();
    }

    /** IP deste aparelho na rede que alcança target (não envia nada). */
    static String localIp(String target) throws IOException {
        DatagramSocket s = new DatagramSocket();
        try {
            s.connect(InetAddress.getByName(target), 1900);
            return s.getLocalAddress().getHostAddress();
        } finally { s.close(); }
    }

    static boolean isPhilips(String ip) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, 1925), 700);
        } catch (IOException e) {
            return false;
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
        try {
            return request("http://" + ip + ":1925/1/system", null, null, null).contains("nettvversion");
        } catch (IOException e) {
            return false;
        }
    }

    // ---- DLNA ----

    /** Lê do descritor o endereço e a versão do AVTransport. */
    private synchronized void loadAvt() throws IOException {
        if (avtUrl != null) return;
        String base = "http://" + ip + ":2870/";
        String xml = request(base + "dmr.xml", null, null, null);
        Matcher m = Pattern.compile("<serviceType>(" + Pattern.quote(AVT) + "\\d+)</serviceType>.*?<controlURL>(.*?)</controlURL>",
                Pattern.DOTALL).matcher(xml);
        if (!m.find()) throw new IOException("TV sem AVTransport");
        avtType = m.group(1);
        avtUrl = new URL(new URL(base), m.group(2).trim()).toString();
    }

    private String avt(String action, String args) throws IOException {
        loadAvt();
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + " xmlns:u=\"" + avtType
                + "\"><InstanceID>0</InstanceID>" + args + "</u:" + action + "></s:Body></s:Envelope>";
        return request(avtUrl, body, "text/xml; charset=\"utf-8\"", "\"" + avtType + "#" + action + "\"");
    }

    void open(String mediaUrl, String title, String mime) throws IOException {
        // com algo ainda aberto a TV recusa a troca, e o Stop dela demora a valer
        try { stop(); } catch (IOException ignored) { /* dá erro quando já está parada */ }
        for (int i = 0; i < 10 && !stopped(state()); i++) {
            try { Thread.sleep(500); } catch (InterruptedException e) { throw new IOException("cancelado"); }
        }
        String cls = mime.startsWith("image/") ? "imageItem.photo"
                : mime.startsWith("audio/") ? "audioItem.musicTrack" : "videoItem";
        String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>"
                + esc(title) + "</dc:title><upnp:class>object.item." + cls + "</upnp:class><res protocolInfo=\"http-get:*:"
                + esc(mime) + ":" + MediaServer.features(mime) + "\">" + esc(mediaUrl) + "</res></item></DIDL-Lite>";
        avt("SetAVTransportURI", "<CurrentURI>" + esc(mediaUrl) + "</CurrentURI><CurrentURIMetaData>" + esc(didl) + "</CurrentURIMetaData>");
        play();
    }

    void play() throws IOException { avt("Play", "<Speed>1</Speed>"); }
    void pause() throws IOException { avt("Pause", ""); }
    void stop() throws IOException { avt("Stop", ""); }
    void seek(int sec) throws IOException { avt("Seek", "<Unit>REL_TIME</Unit><Target>" + hms(sec) + "</Target>"); }

    static boolean stopped(String state) { return state.equals("STOPPED") || state.equals("NO_MEDIA_PRESENT"); }

    String state() throws IOException { return tag(avt("GetTransportInfo", ""), "CurrentTransportState"); }

    /** {posição, duração} em segundos; 0 quando a TV não sabe. */
    int[] position() throws IOException {
        String r = avt("GetPositionInfo", "");
        return new int[] { secs(tag(r, "RelTime")), secs(tag(r, "TrackDuration")) };
    }

    // ---- utilidades ----

    static String hms(int s) {
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    static int secs(String t) {
        Matcher m = Pattern.compile("(\\d+):(\\d+):(\\d+).*").matcher(t);
        return m.matches() ? Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Integer.parseInt(m.group(3)) : 0;
    }

    static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + "[^>]*>(.*?)</" + name + ">", Pattern.DOTALL).matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    static String esc(String s) {
        // caracteres de controle são inválidos em XML
        return s.replaceAll("[\\x00-\\x1f]", " ").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static String request(String url, String body, String type, String soapAction) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Connection", "close"); // keep-alive reaproveitado falha no Android antigo
            if (soapAction != null) c.setRequestProperty("SOAPAction", soapAction);
            if (body != null) {
                byte[] b = body.getBytes("UTF-8");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                c.setFixedLengthStreamingMode(b.length);
                OutputStream o = c.getOutputStream();
                o.write(b);
                o.close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : read(in);
            if (code >= 400) {
                String why = tag(text, "errorDescription");
                throw new IOException("TV respondeu " + code + (why.length() > 0 ? ": " + why : ""));
            }
            return text;
        } finally { c.disconnect(); }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        in.close();
        return o.toString("UTF-8");
    }
}
