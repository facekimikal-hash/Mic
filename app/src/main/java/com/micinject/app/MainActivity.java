package com.micinject.app;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.IBinder;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private TextView out;
    private volatile IMicService svc;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            svc = IMicService.Stub.asInterface(b);
            log("Servicio Shizuku conectado");
        }
        @Override public void onServiceDisconnected(ComponentName n) { svc = null; log("Servicio desconectado"); }
    };

    private Shizuku.UserServiceArgs args() {
        return new Shizuku.UserServiceArgs(new ComponentName(getPackageName(), MicService.class.getName()))
                .daemon(false).processNameSuffix("mic").debuggable(true).version(1);
    }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 64, 32, 32);
        addBtn(root, "1. Permiso de Shizuku", this::askPermission);
        addBtn(root, "2. Conectar servicio", this::connect);
        addBtn(root, "3. Inyectar tono 20 s", () -> call(() -> svc.start(20)));
        addBtn(root, "4. Autotest (graba y analiza)", this::autotest);
        addBtn(root, "5. Diagnostico (logcat)", () -> call(() -> svc.diagnose()));
        addBtn(root, "6. Probar pm grant", () -> call(() -> svc.grant()));
        addBtn(root, "Detener", () -> call(() -> svc.stop()));
        out = new TextView(this);
        out.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(out);
        root.addView(sv);
        setContentView(root);
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 0);
        log("Abre Shizuku, verifica que dice 'en ejecucion', y sigue los pasos 1 a 4.");
    }

    private interface Job { String run() throws Exception; }

    private void addBtn(LinearLayout p, String t, Runnable r) {
        Button b = new Button(this);
        b.setText(t);
        b.setOnClickListener(v -> r.run());
        p.addView(b);
    }

    private void log(String m) { runOnUiThread(() -> out.append(m + "\n\n")); }

    private void call(Job j) {
        if (svc == null) { log("Primero conecta el servicio (paso 2)"); return; }
        new Thread(() -> { try { log(j.run()); } catch (Throwable e) { log("Error: " + e); } }).start();
    }

    private void askPermission() {
        try {
            if (!Shizuku.pingBinder()) { log("Shizuku no esta corriendo"); return; }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) log("Permiso ya concedido");
            else Shizuku.requestPermission(1);
        } catch (Throwable e) { log("Error: " + e); }
    }

    private void connect() {
        try {
            if (!Shizuku.pingBinder()) { log("Shizuku no esta corriendo"); return; }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) { log("Falta el permiso (paso 1)"); return; }
            Shizuku.bindUserService(args(), conn);
            log("Conectando...");
        } catch (Throwable e) { log("Error: " + e); }
    }

    private void autotest() {
        if (svc == null) { log("Primero conecta el servicio (paso 2)"); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            log("Concede el permiso de microfono a la app"); return;
        }
        new Thread(() -> {
            try {
                log(svc.start(8));
                Thread.sleep(1500);
                int rate = 48000, n = rate * 2;
                int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, n * 2));
                short[] b = new short[n];
                r.startRecording();
                int got = 0;
                while (got < n) { int k = r.read(b, got, n - got); if (k <= 0) break; got += k; }
                r.stop(); r.release();
                double sumSq = 0, re = 0, im = 0; int peak = 0;
                for (int i = 0; i < got; i++) {
                    sumSq += (double) b[i] * b[i];
                    double a = 2 * Math.PI * 440.0 * i / rate;
                    re += b[i] * Math.cos(a); im += b[i] * Math.sin(a);
                    peak = Math.max(peak, Math.abs(b[i]));
                }
                double ratio = sumSq > 0 ? (re * re + im * im) / (sumSq * got / 2.0) : 0;
                log(String.format("Muestras=%d pico=%d tono440=%.2f\n%s", got, peak, ratio,
                        ratio > 0.5 ? "FUNCIONA: el microfono recibio el tono inyectado" : "No se detecto el tono (la inyeccion no llego al microfono)"));
            } catch (Throwable e) { log("Error: " + e); }
        }).start();
    }
}
