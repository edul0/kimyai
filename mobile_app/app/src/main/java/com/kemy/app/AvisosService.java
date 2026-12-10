package com.kemy.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Avisos do PC no celular (mesmo com o app fechado): o PC manda, cifrado com o segredo da casa, coisas como
 *  "o PC está esquentando" ou "terminei o site" — e isto vira notificação. Só aceita mensagens que abrem
 *  com o segredo (que só aparelhos pareados recebem), recentes e sem repetição. */
public class AvisosService extends Service {
    private static final String CANAL_FIXO = "kemy_conectada", CANAL_AVISO = "kemy_avisos", CANAL_ALARME = "kemy_alarme";
    private volatile boolean rodando = false;
    private Thread laco;
    private final Map<String, Long> vistos = new LinkedHashMap<>();
    private int nId = 7300;

    static String topico(String casaTopico) { return casaTopico + "-av"; }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        canais();
        Notification n = base(CANAL_FIXO).setContentText("Recebendo avisos do PC").setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7102, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(7102, n);
        if (!rodando) {
            rodando = true;
            laco = new Thread(this::ouvir, "kemy-avisos");
            laco.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        rodando = false;
        if (laco != null) laco.interrupt();
        super.onDestroy();
    }

    private void canais() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CANAL_FIXO) == null)
            nm.createNotificationChannel(new NotificationChannel(CANAL_FIXO, "Kemy conectada", NotificationManager.IMPORTANCE_MIN));
        if (nm.getNotificationChannel(CANAL_AVISO) == null)
            nm.createNotificationChannel(new NotificationChannel(CANAL_AVISO, "Avisos do PC", NotificationManager.IMPORTANCE_HIGH));
        if (nm.getNotificationChannel(CANAL_ALARME) == null) {   // despertador/timer: toca como alarme
            NotificationChannel al = new NotificationChannel(CANAL_ALARME, "Despertador e timer", NotificationManager.IMPORTANCE_HIGH);
            Uri som = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (som == null) som = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            al.setSound(som, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            al.enableVibration(true);
            al.setVibrationPattern(new long[]{0, 600, 400, 600, 400, 600});
            al.setBypassDnd(true);
            nm.createNotificationChannel(al);
        }
    }

    private Notification.Builder base(String canal) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, canal) : new Notification.Builder(this);
        Intent abrir = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, abrir, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return b.setSmallIcon(android.R.drawable.stat_notify_more).setContentTitle("Kemy").setContentIntent(pi);
    }

    private void ouvir() {
        String since = String.valueOf(System.currentTimeMillis() / 1000);
        while (rodando) {
            SharedPreferences p = Casa.cofre(this);
            String topico = p.getString("casa_topico", ""), segredo = p.getString("casa_chave", "");
            if (!p.getBoolean("avisos", false)) { stopSelf(); return; }
            if (!Casa.topicoOk(topico) || segredo.isEmpty()) { dormir(30000); continue; }
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(Casa.NTFY + topico(topico) + "/json?since=" + since).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(90000);
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                    String linha;
                    while (rodando && (linha = r.readLine()) != null) {
                        JSONObject ev = new JSONObject(linha);
                        if (!"message".equals(ev.optString("event"))) continue;
                        since = ev.optString("id", since);
                        mostrar(segredo, ev.optString("message", ""));
                    }
                }
            } catch (Exception e) {
                dormir(5000);
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private void mostrar(String segredo, String msg) {
        Object[] a = Casa.abrir(segredo, msg);
        if (a == null) return;
        String id = (String) a[0];
        JSONObject j = (JSONObject) a[1];
        long agora = System.currentTimeMillis();
        if (!"aviso".equals(j.optString("t")) || Math.abs(agora / 1000 - j.optLong("ts", 0)) > 600 || vistos.containsKey(id)) return;
        vistos.put(id, agora);
        if (vistos.size() > 200) vistos.remove(vistos.keySet().iterator().next());
        String titulo = j.optString("titulo", "Kemy"), txt = j.optString("txt", "");
        if (titulo.length() > 60) titulo = titulo.substring(0, 60);
        if (txt.length() > 400) txt = txt.substring(0, 400);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        boolean alarme = j.optInt("alarme", 0) == 1;
        Notification.Builder nb = base(alarme ? CANAL_ALARME : CANAL_AVISO).setContentTitle(titulo).setContentText(txt)
                .setStyle(new Notification.BigTextStyle().bigText(txt)).setAutoCancel(true);
        if (alarme) {
            nb.setCategory(Notification.CATEGORY_ALARM);
            if (Build.VERSION.SDK_INT < 26) {
                nb.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)).setPriority(Notification.PRIORITY_MAX);
            }
        }
        Notification n = nb.build();
        if (alarme) n.flags |= Notification.FLAG_INSISTENT;   // repete o som até tocar/arrastar a notificação
        nm.notify(nId++ > 7399 ? (nId = 7300) : nId, n);
    }

    private void dormir(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
