package br.tvphilips;

import java.io.*;
import java.util.Arrays;

/** Teste real: toca um arquivo por alguns segundos. Uso: LiveTest IP arquivo mime */
public class LiveTest {
    public static void main(String[] a) throws Exception {
        Tv tv = new Tv(a[0]);
        File f = new File(a[1]);
        int[] opens = new int[1];
        MediaServer s = new MediaServer(a[0], "/teste.bin", a[2], f.length(), off -> {
            opens[0]++;
            FileInputStream in = new FileInputStream(f);
            in.getChannel().position(off);
            return in;
        });
        try {
            tv.open("http://" + Tv.localIp(a[0]) + ":" + s.port() + "/teste.bin", "Teste do app", a[2]);
            for (int i = 0; i < 5; i++) { Thread.sleep(1000); log(tv, opens[0]); }
            System.out.println("-- troca com o anterior tocando");
            tv.open("http://" + Tv.localIp(a[0]) + ":" + s.port() + "/teste.bin", "Teste 2", a[2]);
            for (int i = 0; i < 5; i++) { Thread.sleep(1000); log(tv, opens[0]); }
            if (!a[2].startsWith("image/")) {
                tv.pause(); Thread.sleep(1500); System.out.print("pausa   "); log(tv, opens[0]);
                tv.play(); Thread.sleep(1500); System.out.print("play    "); log(tv, opens[0]);
                tv.seek(2); Thread.sleep(2500); System.out.print("seek 2s "); log(tv, opens[0]);
            }
        } finally {
            try { tv.stop(); } catch (IOException e) { System.out.println("stop: " + e.getMessage()); }
            Thread.sleep(1000); System.out.print("stop    "); log(tv, opens[0]);
            s.close();
        }
    }

    static void log(Tv tv, int opens) throws IOException {
        System.out.println(tv.state() + " " + Arrays.toString(tv.position()) + " pedidos=" + opens);
    }
}
