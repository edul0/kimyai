package com.kemy.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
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

/** Estação de casa: fica ouvindo (1 conexão aberta no ntfy) e, quando você pede de longe, liga o PC pela rede de casa.
 *  Só obedece mensagens cifradas com o segredo da casa (que só aparelhos pareados com o PC recebem). */
public class EstacaoService extends Service {
    private static final String CANAL = "kemy_estacao";
    private volatile boolean rodando = false;
    private Thread laco;
    private final Map<String, Long> vistos = new LinkedHashMap<>();
    private long ultimoPedido = 0;

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = notificacao("Estação de casa ligada — posso ligar o PC quando você pedir de longe.");
        if (Build.VERSION.SDK_INT >= 29) startForeground(7101, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(7101, n);
        if (!rodando) {
            rodando = true;
            laco = new Thread(this::ouvir, "kemy-estacao");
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

    private Notification notificacao(String txt) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CANAL) == null)
            nm.createNotificationChannel(new NotificationChannel(CANAL, "Estação de casa", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CANAL) : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_lock_power_off).setContentTitle("Kemy").setContentText(txt)
                .setOngoing(true).build();
    }

    private void ouvir() {
        String since = String.valueOf(System.currentTimeMillis() / 1000);
        while (rodando) {
            SharedPreferences p = Casa.cofre(this);
            String topico = p.getString("casa_topico", ""), segredo = p.getString("casa_chave", "");
            if (!p.getBoolean("estacao", false)) { stopSelf(); return; }
            if (!Casa.topicoOk(topico) || segredo.isEmpty()) { dormir(30000); continue; }
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(Casa.NTFY + topico + "/json?since=" + since).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(90000);   // o ntfy manda "keepalive" a cada ~45s
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                    String linha;
                    while (rodando && (linha = r.readLine()) != null) {
                        JSONObject ev = new JSONObject(linha);
                        if (!"message".equals(ev.optString("event"))) continue;
                        since = ev.optString("id", since);
                        atender(p, segredo, ev.optString("message", ""));
                    }
                }
            } catch (Exception e) {
                dormir(5000);
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private void atender(SharedPreferences p, String segredo, String msg) {
        Object[] a = Casa.abrir(segredo, msg);
        if (a == null) return;
        String id = (String) a[0];
        JSONObject j = (JSONObject) a[1];
        long agora = System.currentTimeMillis();
        if (Math.abs(agora / 1000 - j.optLong("ts", 0)) > 120 || vistos.containsKey(id)) return;   // velha ou repetida
        vistos.put(id, agora);
        if (vistos.size() > 200) vistos.remove(vistos.keySet().iterator().next());
        if (agora - ultimoPedido < 10000) return;   // no máx. 1 pedido a cada 10s
        ultimoPedido = agora;
        String resp = j.optString("resp", "");
        if (!"acordar".equals(j.optString("acao")) || !Casa.topicoOk(resp)) return;
        String mac = p.getString("pc_mac", ""), pcUrl = p.getString("pc_url", "");
        new Thread(() -> {
            try {
                if (Casa.pcRespondendo(pcUrl)) { responder(segredo, resp, id, "ja_ligado"); return; }
                Casa.wol(mac, pcUrl);
                responder(segredo, resp, id, "enviado");
                for (int i = 0; i < 30 && rodando; i++) {   // até ~2,5 min esperando o PC subir
                    dormir(5000);
                    if (Casa.pcRespondendo(pcUrl)) { responder(segredo, resp, id, "ligou"); return; }
                    if (i == 11) Casa.wol(mac, pcUrl);   // insiste uma vez
                }
                responder(segredo, resp, id, "sem_resposta");
            } catch (Exception e) {
                try { responder(segredo, resp, id, "erro"); } catch (Exception ignored) { }
            }
        }).start();
    }

    private void responder(String segredo, String resp, String id, String etapa) throws Exception {
        Casa.publicar(resp, Casa.fechar(segredo, id, new JSONObject().put("etapa", etapa)
                .put("ts", System.currentTimeMillis() / 1000)));
    }

    private void dormir(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
