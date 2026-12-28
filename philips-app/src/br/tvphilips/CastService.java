package br.tvphilips;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Serve a mídia para a TV e mantém CPU e Wi-Fi acordados só enquanto ela está tocando. */
public class CastService extends Service {
    static final String STOP = "stop", IP = "ip";
    private static final String REFUSED = "A TV não abriu este arquivo. O formato pode não ser aceito (H.265 ou 4K, por exemplo).";
    /** Lidos pela tela a cada segundo. */
    static volatile String status = "Nenhuma mídia na TV.";
    static volatile boolean active;

    private ScheduledExecutorService worker;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private MediaServer server;
    private Tv tv;
    private String title;
    private boolean image, played;
    private int idle, failures, loading, castId;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        cpu = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvphilips:envio");
        wifi = ((WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE))
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvphilips:envio");
        cpu.acquire();
        wifi.acquire();
        active = true;
        worker = Executors.newSingleThreadScheduledExecutor();
        worker.scheduleWithFixedDelay(this::watch, 3, 3, TimeUnit.SECONDS);
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        if (i != null && STOP.equals(i.getAction())) {
            worker.execute(() -> {
                try { if (tv != null) tv.stop(); } catch (IOException ignored) { }
                finish("Reprodução encerrada.", startId);
            });
        } else if (i != null && i.getData() != null) {
            startForeground(1, notification());
            status = "Enviando…";
            worker.execute(() -> cast(i.getData(), i.getType(), i.getStringExtra(IP), startId));
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        active = false;
        worker.shutdownNow();
        if (server != null) server.close();
        if (wifi.isHeld()) wifi.release();
        if (cpu.isHeld()) cpu.release();
    }

    /** Com o id, um envio mais novo já na fila não é derrubado junto. */
    private void finish(String why, int id) {
        status = why;
        stopSelf(id);
    }

    private void cast(Uri uri, String mime, String ip, int id) {
        castId = id;
        try {
            if (server != null) { server.close(); server = null; }
            title = uri.getLastPathSegment();
            long size = -1;
            if ("content".equals(uri.getScheme())) {
                Cursor c = getContentResolver().query(uri, null, null, null, null);
                if (c != null) {
                    int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME), z = c.getColumnIndex(OpenableColumns.SIZE);
                    if (c.moveToFirst()) {
                        if (n >= 0 && !c.isNull(n)) title = c.getString(n);
                        if (z >= 0 && !c.isNull(z)) size = c.getLong(z);
                    }
                    c.close();
                }
            }
            if (title == null) title = "Mídia";
            mime = mime(uri, mime, title);
            image = mime.startsWith("image/");

            MediaServer.Source source;
            if (image && !mime.matches("image/(jpeg|png|gif)")) { // HEIC, WebP etc.: a TV não abre
                byte[] jpeg = toJpeg(uri);
                mime = "image/jpeg";
                size = jpeg.length;
                source = off -> new ByteArrayInputStream(jpeg, (int) off, jpeg.length - (int) off);
            } else {
                AssetFileDescriptor f = open(uri);
                long real = f.getLength();
                f.close();
                if (real > 0) size = real;
                if (size <= 0) throw new IOException("Tamanho desconhecido. Baixe o arquivo para o celular e tente de novo.");
                source = off -> openAt(uri, off);
            }

            tv = new Tv(ip);
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            String path = "/" + Long.toHexString(new java.security.SecureRandom().nextLong()) + (ext == null ? "" : "." + ext);
            server = new MediaServer(ip, path, mime, size, source);
            played = false;
            idle = failures = loading = 0;
            tv.open("http://" + Tv.localIp(ip) + ":" + server.port() + path, title, mime);
            status = "Na TV: " + title;
        } catch (Exception | OutOfMemoryError e) { // provedores de arquivo lançam de tudo; nada pode derrubar o app
            finish("Não deu para enviar. " + (e.getMessage() == null ? "" : e.getMessage()), id);
        }
    }

    /** Encerra sozinho quando a TV termina, para não gastar bateria. */
    private void watch() {
        if (tv == null || server == null) return;
        try {
            String s = tv.state();
            failures = 0;
            if (Tv.stopped(s)) {
                if (++idle >= 3) finish(played || image ? "Reprodução encerrada." : REFUSED, castId);
            } else {
                idle = 0;
                if (s.equals("PLAYING")) played = true;
                else if (!played && ++loading >= 10) { // ~30 s: a TV fica presa em arquivos que não decodifica
                    finish(REFUSED, castId);
                    tv.stop();
                }
            }
        } catch (IOException e) {
            if (++failures >= 5) finish("A TV parou de responder.", castId);
        }
    }

    private String mime(Uri uri, String given, String name) {
        String m = getContentResolver().getType(uri);
        if (m == null || m.contains("*") || m.equals("application/octet-stream")) m = given;
        if (m == null || m.contains("*") || m.equals("application/octet-stream")) {
            String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.US);
            m = ext.equals("mkv") ? "video/x-matroska" : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        }
        return m == null ? "video/mp4" : m;
    }

    private AssetFileDescriptor open(Uri uri) throws IOException {
        AssetFileDescriptor f = getContentResolver().openAssetFileDescriptor(uri, "r");
        if (f == null) throw new IOException("Arquivo indisponível.");
        return f;
    }

    private InputStream openAt(Uri uri, long offset) throws IOException {
        AssetFileDescriptor f = open(uri);
        ParcelFileDescriptor.AutoCloseInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(f.getParcelFileDescriptor());
        try {
            try {
                in.getChannel().position(f.getStartOffset() + offset);
            } catch (IOException pipe) { // provedor sem acesso aleatório: descarta até o ponto
                byte[] b = new byte[64 * 1024];
                for (long left = offset; left > 0; ) {
                    int n = in.read(b, 0, (int) Math.min(b.length, left));
                    if (n < 0) throw new EOFException();
                    left -= n;
                }
            }
            return in;
        } catch (IOException e) { in.close(); throw e; }
    }

    private byte[] toJpeg(Uri uri) throws IOException {
        Bitmap b;
        if (Build.VERSION.SDK_INT >= 28) {
            b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), uri), (d, info, src) -> {
                d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                d.setTargetSampleSize(sample(info.getSize().getWidth(), info.getSize().getHeight()));
            });
        } else {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = openAt(uri, 0);
            BitmapFactory.decodeStream(in, null, o);
            in.close();
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample(o.outWidth, o.outHeight);
            in = openAt(uri, 0);
            b = BitmapFactory.decodeStream(in, null, o);
            in.close();
            if (b == null) throw new IOException("Este Android não abre esse formato de imagem.");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 90, out);
        b.recycle();
        return out.toByteArray();
    }

    /** Reduz pela metade enquanto sobrar resolução para uma tela Full HD. */
    private static int sample(int w, int h) {
        int s = 1;
        while (Math.max(w, h) / (s * 2) >= 1920) s *= 2;
        return s;
    }

    @SuppressWarnings("deprecation")
    private Notification notification() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(
                    new NotificationChannel("envio", "Envio para a TV", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "envio");
        } else b = new Notification.Builder(this);
        int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent show = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), f);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, CastService.class).setAction(STOP), f);
        return b.setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Enviando mídia para a TV")
                .setOngoing(true).setContentIntent(show)
                .addAction(android.R.drawable.ic_media_pause, "Parar", stop).build();
    }
}
