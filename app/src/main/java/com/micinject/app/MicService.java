package com.micinject.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.HandlerThread;
import android.os.Looper;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.InvocationTargetException;

/** Corre como usuario shell dentro de Shizuku. */
public class MicService extends IMicService.Stub {
    private final Context ctx;
    private Object policy;
    private AudioManager am;
    private AudioTrack track;
    private HandlerThread ht;
    private volatile boolean running;

    public MicService() { ctx = null; }
    public MicService(Context c) { ctx = c; }

    @Override public void destroy() { stop(); System.exit(0); }

    private Context getCtx() throws Exception {
        if (ctx != null) return ctx;
        if (Looper.myLooper() == null) Looper.prepare();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object t = at.getMethod("systemMain").invoke(null);
        return (Context) at.getMethod("getSystemContext").invoke(t);
    }

    @Override
    public synchronized String start(int seconds) {
        StringBuilder log = new StringBuilder();
        try {
            cleanup();
            HiddenApiBypass.addHiddenApiExemptions("L");
            Context c = getCtx();
            log.append("uid=").append(android.os.Process.myUid()).append(" pkg=").append(c.getOpPackageName()).append("\n");

            Class<?> ruleC = Class.forName("android.media.audiopolicy.AudioMixingRule");
            Class<?> ruleB = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
            Class<?> mixC = Class.forName("android.media.audiopolicy.AudioMix");
            Class<?> mixB = Class.forName("android.media.audiopolicy.AudioMix$Builder");
            Class<?> polC = Class.forName("android.media.audiopolicy.AudioPolicy");
            Class<?> polB = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");

            int rulePreset = ruleC.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null);
            Object rb = ruleB.getConstructor().newInstance();
            // MIC, CAMCORDER, VOICE_RECOGNITION, VOICE_COMMUNICATION, UNPROCESSED
            for (int src : new int[]{1, 5, 6, 7, 9}) {
                Object ab = new AudioAttributes.Builder();
                AudioAttributes.Builder.class.getMethod("setCapturePreset", int.class).invoke(ab, src);
                AudioAttributes aa = ((AudioAttributes.Builder) ab).build();
                ruleB.getMethod("addMixRule", int.class, Object.class).invoke(rb, rulePreset, aa);
            }
            Object rule = ruleB.getMethod("build").invoke(rb);

            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            Object mb = mixB.getConstructor(ruleC).newInstance(rule);
            mixB.getMethod("setFormat", AudioFormat.class).invoke(mb, fmt);
            mixB.getMethod("setRouteFlags", int.class).invoke(mb, mixC.getField("ROUTE_FLAG_LOOP_BACK").getInt(null));
            Object mix = mixB.getMethod("build").invoke(mb);

            ht = new HandlerThread("micpolicy");
            ht.start();
            Object pb = polB.getConstructor(Context.class).newInstance(c);
            polB.getMethod("setLooper", Looper.class).invoke(pb, ht.getLooper());
            polB.getMethod("addMix", mixC).invoke(pb, mix);
            policy = polB.getMethod("build").invoke(pb);

            am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            int res = (Integer) AudioManager.class.getMethod("registerAudioPolicy", polC).invoke(am, policy);
            log.append("registerAudioPolicy=").append(res).append("\n");
            if (res != 0) {
                cleanup();
                return log.append("FALLO: el sistema rechazo la politica").toString();
            }

            final AudioTrack t = (AudioTrack) polC.getMethod("createAudioTrackSource", mixC).invoke(policy, mix);
            track = t;
            running = true;
            final int ch = t.getChannelCount();
            final int secs = seconds;
            new Thread(() -> {
                try {
                    t.play();
                    int rate = 48000, chunk = rate / 10;
                    short[] buf = new short[chunk * ch];
                    double ph = 0;
                    for (int i = 0; i < secs * 10 && running; i++) {
                        for (int k = 0; k < chunk; k++) {
                            short v = (short) (Math.sin(ph) * 16000);
                            ph += 2 * Math.PI * 440 / rate;
                            for (int j = 0; j < ch; j++) buf[k * ch + j] = v;
                        }
                        t.write(buf, 0, buf.length);
                    }
                } catch (Throwable ignored) {
                }
                synchronized (MicService.this) {
                    if (track == t) cleanup();
                }
            }).start();
            return log.append("OK: tono 440 Hz inyectandose (").append(seconds).append(" s)").toString();
        } catch (Throwable e) {
            Throwable r = (e instanceof InvocationTargetException && e.getCause() != null) ? e.getCause() : e;
            cleanup();
            return log.append("ERROR: ").append(r).toString();
        }
    }

    @Override
    public synchronized String diagnose() {
        StringBuilder sb = new StringBuilder();
        try {
            Context c = getCtx();
            sb.append("uid=").append(android.os.Process.myUid()).append("\n");
            // Check MODIFY_AUDIO_ROUTING at the shell uid
            int perm = c.checkPermission("android.permission.MODIFY_AUDIO_ROUTING", android.os.Process.myPid(), android.os.Process.myUid());
            sb.append("MODIFY_AUDIO_ROUTING=").append(perm == android.content.pm.PackageManager.PERMISSION_GRANTED ? "GRANTED" : "DENIED").append("\n");
            // Clear logcat, retry register, then grab the relevant lines
            Runtime.getRuntime().exec(new String[]{"logcat", "-c"}).waitFor();
            String r = start(1);
            sb.append(r).append("\n--- logcat ---\n");
            Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "200"});
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) {
                String low = line.toLowerCase();
                if (low.contains("audiopolicy") || low.contains("audioservice") || low.contains("audio_policy")
                        || low.contains("permission") || low.contains("micinject")) {
                    sb.append(line).append("\n");
                }
            }
        } catch (Throwable e) {
            sb.append("ERROR diagnose: ").append(e);
        }
        return sb.toString();
    }

    @Override
    public synchronized String stop() {
        cleanup();
        return "Detenido";
    }

    @Override
    public String grant() {
        StringBuilder sb = new StringBuilder();
        try {
            Process p = new ProcessBuilder("pm", "grant", "com.micinject.app",
                    "android.permission.MODIFY_AUDIO_ROUTING").redirectErrorStream(true).start();
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append("\n");
            int code = p.waitFor();
            sb.append("pm grant salio con codigo ").append(code);
            if (code == 0 && sb.indexOf("Exception") < 0) sb.append(" (sin error: ahora pulsa 4 Autotest)");
        } catch (Throwable e) {
            sb.append("ERROR grant: ").append(e);
        }
        return sb.toString();
    }

    private void cleanup() {
        running = false;
        try { if (track != null) { track.stop(); track.release(); } } catch (Throwable ignored) {}
        track = null;
        try {
            if (policy != null && am != null) {
                AudioManager.class.getMethod("unregisterAudioPolicy", Class.forName("android.media.audiopolicy.AudioPolicy")).invoke(am, policy);
            }
        } catch (Throwable ignored) {}
        policy = null;
        if (ht != null) { ht.quitSafely(); ht = null; }
    }
}
