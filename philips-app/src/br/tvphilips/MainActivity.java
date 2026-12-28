package br.tvphilips;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {
    private interface Net { void run(Tv tv) throws IOException; }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicInteger pending = new AtomicInteger();
    private final Runnable tick = this::refresh;
    private ExecutorService net;
    private SharedPreferences prefs;
    private Tv tv;
    private Intent waiting; // mídia compartilhada antes de a TV ser encontrada
    private boolean searching, dragging;
    private SeekBar seek;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        net = Executors.newSingleThreadExecutor();
        prefs = getPreferences(MODE_PRIVATE);
        seek = (SeekBar) findViewById(R.id.seek);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) time(p, s.getMax()); }
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                int to = s.getProgress();
                send(t -> t.seek(to));
            }
        });
        String ip = prefs.getString("ip", null);
        if (ip != null) tv = new Tv(ip);
        showTv();
        tab(findViewById(R.id.tabKeys));
        if (state == null) shared(getIntent());
        if (tv == null) search(null);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); shared(i); }
    @Override protected void onResume() { super.onResume(); refresh(); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }
    @Override protected void onDestroy() { super.onDestroy(); net.shutdownNow(); }

    // ---- TV ----

    private void showTv() {
        ((TextView) findViewById(R.id.tv)).setText(searching ? "Procurando a TV…" : tv == null ? "TV não encontrada" : "TV " + tv.ip);
    }

    private void setTv(String ip) {
        tv = new Tv(ip);
        prefs.edit().putString("ip", ip).apply();
        showTv();
        if (waiting != null) { Intent w = waiting; waiting = null; cast(w); }
    }

    public void search(View v) {
        if (searching) return;
        searching = true;
        showTv();
        new Thread(() -> {
            String ip = null;
            try {
                ip = Tv.discover(3000);
                if (ip == null) ip = Tv.scan(Tv.localIp("239.255.255.250"));
            } catch (IOException | InterruptedException ignored) { /* tratado como não encontrada */ }
            String found = ip;
            ui.post(() -> {
                searching = false;
                if (isFinishing()) return;
                if (found != null) setTv(found);
                else { showTv(); toast("TV não encontrada. Ela está ligada e na mesma Wi-Fi?"); }
            });
        }).start();
    }

    public void askIp(View v) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_PHONE);
        e.setText(tv == null ? "192.168.1." : tv.ip);
        new AlertDialog.Builder(this).setTitle("IP da TV").setView(e).setNegativeButton("Cancelar", null)
                .setPositiveButton("Salvar", (d, w) -> {
                    String ip = e.getText().toString().trim();
                    if (ip.matches("(\\d{1,3}\\.){3}\\d{1,3}")) setTv(ip); else toast("IP inválido");
                }).show();
    }

    /** Executa fora da tela e avisa se falhar. */
    private void send(Net action) {
        Tv t = tv;
        if (t == null) { toast("Procure a TV primeiro"); return; }
        if (pending.get() > 4) return; // TV sem resposta: não acumula toques
        pending.incrementAndGet();
        net.execute(() -> {
            try { action.run(t); }
            catch (IOException e) {
                String m = e.getMessage();
                ui.post(() -> toast(m != null && m.startsWith("TV respondeu") ? m : "A TV não respondeu. Ela está ligada?"));
            } finally { pending.decrementAndGet(); }
        });
    }

    public void key(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        String k = (String) v.getTag();
        send(t -> t.key(k));
    }

    // ---- mídia ----

    public void tab(View v) {
        boolean media = v.getId() == R.id.tabMedia;
        findViewById(R.id.keys).setVisibility(media ? View.GONE : View.VISIBLE);
        findViewById(R.id.media).setVisibility(media ? View.VISIBLE : View.GONE);
        findViewById(R.id.tabKeys).setSelected(!media);
        findViewById(R.id.tabMedia).setSelected(media);
    }

    public void pick(View v) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .putExtra("android.intent.extra.MIME_TYPES", new String[] { "video/*", "image/*", "audio/*" });
        try { startActivityForResult(i, 1); }
        catch (ActivityNotFoundException e) { toast("Nenhum gerenciador de arquivos. Use Compartilhar na galeria."); }
    }

    @Override protected void onActivityResult(int req, int result, Intent d) {
        if (result == RESULT_OK && d != null && d.getData() != null) cast(media(d.getData(), d.getType()));
    }

    @SuppressWarnings("deprecation")
    private void shared(Intent i) {
        if (!Intent.ACTION_SEND.equals(i.getAction())) return;
        Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u != null) cast(media(u, i.getType()));
    }

    /** A permissão de leitura segue com o Intent, e vale enquanto o serviço rodar. */
    private Intent media(Uri u, String type) {
        return new Intent(this, CastService.class).setDataAndType(u, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private void cast(Intent i) {
        tab(findViewById(R.id.tabMedia));
        if (tv == null) { waiting = i; search(null); return; }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { "android.permission.POST_NOTIFICATIONS" }, 1);
        i.putExtra(CastService.IP, tv.ip);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        } catch (RuntimeException e) { toast("Sem acesso a esse arquivo. Tente pelo botão Escolher."); }
    }

    public void transport(View v) {
        int id = v.getId();
        if (id == R.id.stop && CastService.active) startService(new Intent(this, CastService.class).setAction(CastService.STOP));
        else if (id == R.id.stop) send(Tv::stop);
        else if (!CastService.active) toast("Escolha um arquivo primeiro");
        else if (id == R.id.play) send(Tv::play);
        else send(Tv::pause);
    }

    private void refresh() {
        ui.removeCallbacks(tick);
        ((TextView) findViewById(R.id.status)).setText(CastService.status);
        Tv t = tv;
        if (!CastService.active || t == null) position(0, 0);
        else if (pending.get() == 0) net.execute(() -> {
            try {
                int[] p = t.position();
                ui.post(() -> { if (CastService.active) position(p[0], p[1]); });
            } catch (IOException ignored) { /* o serviço avisa se a TV sumir */ }
        });
        ui.postDelayed(tick, 1000);
    }

    private void position(int now, int total) {
        if (dragging) return;
        seek.setEnabled(total > 0);
        seek.setMax(Math.max(total, 1));
        seek.setProgress(now);
        time(now, total);
    }

    private void time(int now, int total) {
        ((TextView) findViewById(R.id.time)).setText(total > 0 ? Tv.hms(now) + " / " + Tv.hms(total) : "");
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
