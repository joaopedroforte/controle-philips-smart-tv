package br.tvphilips;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;

/** Autoteste do núcleo no PC. Com um IP como argumento, também consulta a TV (só leitura). */
public class CoreTest {
    static void eq(Object got, Object want) {
        if (!String.valueOf(want).equals(String.valueOf(got))) throw new AssertionError("esperado " + want + ", veio " + got);
    }

    public static void main(String[] a) throws Exception {
        eq(Tv.hms(3725), "01:02:05");
        eq(Tv.secs("1:02:05.500"), 3725);
        eq(Tv.secs("NOT_IMPLEMENTED"), 0);
        eq(Tv.esc("a&<\"b\n"), "a&amp;&lt;&quot;b ");
        eq(Arrays.toString(MediaServer.range("bytes=0-99", 1000)), "[0, 99]");
        eq(Arrays.toString(MediaServer.range("bytes=900-", 1000)), "[900, 999]");
        eq(Arrays.toString(MediaServer.range("bytes=-100", 1000)), "[900, 999]");
        eq(Arrays.toString(MediaServer.range("bytes=0-9999", 1000)), "[0, 999]");
        eq(Arrays.toString(MediaServer.range("bytes=1000-", 1000)), "[1, 0]");
        eq(MediaServer.range("lixo", 1000), null);

        final byte[] data = new byte[300000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 31);
        MediaServer.Source src = new MediaServer.Source() {
            public InputStream open(long off) { return new ByteArrayInputStream(data, (int) off, data.length - (int) off); }
        };
        MediaServer s = new MediaServer("127.0.0.1", "/m.mp4", "video/mp4", data.length, src);
        String u = "http://127.0.0.1:" + s.port();
        check(u + "/m.mp4", null, 200, data);
        check(u + "/m.mp4", "bytes=1000-70999", 206, Arrays.copyOfRange(data, 1000, 71000));
        check(u + "/m.mp4", "bytes=300000-", 416, null);
        check(u + "/outro", null, 404, null);
        s.close();
        MediaServer blocked = new MediaServer("10.9.9.9", "/m.mp4", "video/mp4", data.length, src);
        try {
            check("http://127.0.0.1:" + blocked.port() + "/m.mp4", null, 200, data);
            throw new AssertionError("outro aparelho conseguiu baixar");
        } catch (java.io.IOException ok) { }
        blocked.close();
        System.out.println("nucleo: OK");

        if (a.length > 0) {
            long t = System.nanoTime();
            System.out.println("SSDP: " + Tv.discover(4000) + " em " + (System.nanoTime() - t) / 1000000 + " ms");
            t = System.nanoTime();
            System.out.println("varredura: " + Tv.scan(a[0]) + " em " + (System.nanoTime() - t) / 1000000 + " ms");
            Tv tv = new Tv(a[0]);
            System.out.println("estado: " + tv.state() + " posicao: " + Arrays.toString(tv.position()));
        }
    }

    static void check(String url, String range, int code, byte[] body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (range != null) c.setRequestProperty("Range", range);
        eq(c.getResponseCode(), code);
        if (body != null && !Arrays.equals(c.getInputStream().readAllBytes(), body)) throw new AssertionError("bytes diferentes");
    }
}
