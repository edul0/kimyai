package com.kemy.app;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.os.Build;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Kemy no celular — funciona SOZINHA (conversa com a IA direto daqui) e sincroniza com o PC quando ele
 * está na mesma rede. A interface fica em assets/kemy.html; esta classe dá a ela os poderes nativos:
 * IA (as chaves ficam só aqui, nunca no JavaScript), microfone, voz, palmas e abrir o YouTube Music.
 */
public class MainActivity extends AppCompatActivity {

    private WebView web;
    private SharedPreferences prefs;
    private TextToSpeech tts;
    private boolean ttsOk = false;
    private SpeechRecognizer recognizer;
    private volatile boolean listening = false;
    private volatile boolean clapWanted = false;
    private volatile boolean resumed = false;
    private Thread clapThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = abrirCofre();
        try {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            }
            if (Build.VERSION.SDK_INT >= 33 && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
            }
        } catch (Exception ignored) {}

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("pt", "BR"));
                escolherVoz(prefs.getString("tts_voz", ""));
                tts.setSpeechRate(prefs.getFloat("tts_vel", 1.04f));
                tts.setPitch(prefs.getFloat("tts_tom", 1.0f));   // um tiquinho mais viva que o padrão robótico
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    public void onStart(String id) {}
                    public void onDone(String id) { js("window.onSpeakDone&&onSpeakDone()"); }   // conversa contínua
                    public void onError(String id) {}
                });
                ttsOk = true;
            }
        });

        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "KemyNative");
        // a ponte nativa só existe pra NOSSA página: qualquer link externo abre fora do app
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                abrirFora(req.getUrl().toString());
                return true;
            }

            // Avatar do modo voz: o modelo Live2D (ex.: a Miku) mora no PC. A página pede
            // https://kemy-avatar.local/<arquivo> e aqui a gente busca no PC com a chave de pareamento,
            // que nunca passa pro JavaScript.
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!"kemy-avatar.local".equals(u.getHost())) return null;
                return avatarArquivo(u.getEncodedPath() == null ? "/" : u.getEncodedPath());
            }
        });
        web.loadUrl("file:///android_asset/kemy.html");
    }

    /** Chaves de IA e chave do PC ficam CRIPTOGRAFADAS (Android Keystore). Se o aparelho não suportar, cai no normal. */
    private SharedPreferences abrirCofre() {
        try {
            String mestre = androidx.security.crypto.MasterKeys.getOrCreate(androidx.security.crypto.MasterKeys.AES256_GCM_SPEC);
            return androidx.security.crypto.EncryptedSharedPreferences.create("kemy_cofre", mestre, this,
                    androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Exception e) {
            return getSharedPreferences("kemy", Context.MODE_PRIVATE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (clapWanted) startClap();
    }

    @Override
    protected void onPause() {
        resumed = false;
        stopClap();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopClap();
        if (tts != null) tts.shutdown();
        if (recognizer != null) recognizer.destroy();
        super.onDestroy();
    }

    // Avatar (Live2D) que mora no PC: busca com a chave de pareamento (que nunca vai pro JavaScript) e guarda
    // uma cópia no aparelho — assim a Miku aparece mesmo longe de casa / com o PC desligado.
    private WebResourceResponse avatarArquivo(String caminho) {
        java.util.Map<String, String> h = new java.util.HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        String base = prefs.getString("pc_url", ""), tok = prefs.getString("pc_token", "");
        if (caminho.contains("..") || caminho.contains("%2e%2e") || caminho.contains("%2E%2E")) return vazio(h);
        File cache = new File(new File(getFilesDir(), "avatar"), caminho.replaceAll("^/+", "").replace("%20", " "));
        String tipo = caminho.endsWith(".json") || caminho.endsWith("/info") ? "application/json"
                : caminho.endsWith(".png") ? "image/png" : "application/octet-stream";
        if (!base.isEmpty() && !tok.isEmpty()) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(base.replaceAll("/+$", "") + "/m/l2d" + caminho).openConnection();
                c.setRequestProperty("X-Kemy-Token", tok);
                c.setConnectTimeout(2500);
                c.setReadTimeout(20000);
                if (c.getResponseCode() == 200) {
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                        if (bo.size() > 40 * 1024 * 1024) throw new Exception("grande demais");
                    }
                    byte[] dados = bo.toByteArray();
                    try {   // guarda a cópia (só dentro da pasta do app)
                        File dir = cache.getParentFile();
                        if (dir != null && cache.getCanonicalPath().startsWith(new File(getFilesDir(), "avatar").getCanonicalPath())) {
                            dir.mkdirs();
                            FileOutputStream fo = new FileOutputStream(cache);
                            fo.write(dados);
                            fo.close();
                        }
                    } catch (Exception ignored) { }
                    return new WebResourceResponse(tipo, null, 200, "OK", h, new java.io.ByteArrayInputStream(dados));
                }
            } catch (Exception ignored) { }
        }
        try {   // PC fora do alcance: usa a cópia guardada
            if (cache.isFile() && cache.getCanonicalPath().startsWith(new File(getFilesDir(), "avatar").getCanonicalPath())) {
                return new WebResourceResponse(tipo, null, 200, "OK", h, new java.io.FileInputStream(cache));
            }
        } catch (Exception ignored) { }
        return vazio(h);
    }

    private static WebResourceResponse vazio(java.util.Map<String, String> h) {
        return new WebResourceResponse("text/plain", "utf-8", 404, "sem avatar", h, new java.io.ByteArrayInputStream(new byte[0]));
    }

    // voltar do Android: primeiro sai do modo voz (se estiver nele), depois o comportamento normal
    @Override
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("(window.vozVoltar?window.vozVoltar():0)", v -> {
            if (!"1".equals(v)) MainActivity.super.onBackPressed();
        });
    }

    // ---------------------------------------------------------------- voz do celular
    /** Vozes pt-BR instaladas, da melhor qualidade pra pior (as "notInstalled" ficam de fora). */
    private List<android.speech.tts.Voice> vozesPt() {
        List<android.speech.tts.Voice> out = new ArrayList<>();
        try {
            for (android.speech.tts.Voice v : tts.getVoices()) {
                Locale l = v.getLocale();
                if (l == null || !"pt".equals(l.getLanguage()) || !"BR".equalsIgnoreCase(l.getCountry())) continue;
                if (v.getFeatures() != null && v.getFeatures().contains("notInstalled")) continue;
                out.add(v);
            }
            java.util.Collections.sort(out, (a, b) -> b.getQuality() != a.getQuality() ? b.getQuality() - a.getQuality()
                    : Boolean.compare(a.isNetworkConnectionRequired(), b.isNetworkConnectionRequired()));
        } catch (Exception ignored) { }
        return out;
    }

    private void escolherVoz(String nome) {
        try {
            List<android.speech.tts.Voice> vs = vozesPt();
            for (android.speech.tts.Voice v : vs) if (v.getName().equals(nome)) { tts.setVoice(v); return; }
            if (!vs.isEmpty()) tts.setVoice(vs.get(0));   // sem escolha: a melhor que tiver
        } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- utilidades
    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private static byte[] zip(byte[] in) {
        java.util.zip.Deflater d = new java.util.zip.Deflater();
        d.setInput(in);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (!d.finished()) out.write(buf, 0, d.deflate(buf));
        d.end();
        return out.toByteArray();
    }

    private static byte[] unzip(byte[] in) throws Exception {
        java.util.zip.Inflater f = new java.util.zip.Inflater();
        f.setInput(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (!f.finished()) {
            int k = f.inflate(buf);
            if (k == 0 && (f.needsInput() || f.needsDictionary())) break;
            out.write(buf, 0, k);
            if (out.size() > 300_000) throw new Exception("grande demais");
        }
        f.end();
        return out.toByteArray();
    }

    private void cbHttp(String id, int status, String body) {
        js("kemyHttpCb(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(body == null ? "" : body) + ")");
    }

    private static String normaliza(String s) {
        return java.text.Normalizer.normalize(s == null ? "" : s, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    private void abrirFora(String url) {
        try {
            if (url.startsWith("https://") || url.startsWith("http://")) {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }
        } catch (Exception ignored) {}
    }

    private static boolean redePrivada(String host) {
        return host.startsWith("192.168.") || host.startsWith("10.") || host.equals("127.0.0.1")
                || host.matches("172\\.(1[6-9]|2\\d|3[01])\\..*") || host.matches("100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\..*")
                || host.endsWith(".ts.net");   // Tailscale (rede privada criptografada)
    }

    /** HTTP simples. HTTPS pra qualquer lugar; HTTP (sem cadeado) só pra rede local (o PC). */
    private static String[] request(String method, String url, JSONObject headers, String body, int timeoutMs) throws Exception {
        URL u = new URL(url);
        if (!"https".equals(u.getProtocol()) && !("http".equals(u.getProtocol()) && redePrivada(u.getHost()))) {
            throw new IllegalArgumentException("endereço não permitido");
        }
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) KemyApp");
        if (headers != null) {
            Iterator<String> it = headers.keys();
            while (it.hasNext()) { String k = it.next(); c.setRequestProperty(k, headers.optString(k)); }
        }
        if (body != null && !body.isEmpty() && !"GET".equals(method)) {
            c.setDoOutput(true);
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = c.getOutputStream()) { os.write(b); }
        }
        int st = c.getResponseCode();
        InputStream in = st >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0 && total < 3_000_000) { out.write(buf, 0, n); total += n; }
            in.close();
        }
        return new String[]{String.valueOf(st), out.toString("UTF-8")};
    }

    /** Únicos destinos de IA permitidos (fixos no app). */
    private static String URL_FIXA(String nome) {
        switch (nome == null ? "" : nome) {
            case "groq": return "https://api.groq.com/openai/v1/chat/completions";
            case "cerebras": return "https://api.cerebras.ai/v1/chat/completions";
            case "gemini": return "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
            default: return null;
        }
    }

    private JSONArray provedores() {
        try { return new JSONArray(prefs.getString("provs", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    // ---------------------------------------------------------------- palmas (só com o app aberto)
    private void startClap() {
        if (clapThread != null || !resumed) return;
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        clapThread = new Thread(this::clapLoop, "kemy-palmas");
        clapThread.start();
    }

    private void stopClap() {
        Thread t = clapThread;
        clapThread = null;
        if (t != null) t.interrupt();
    }

    private void clapLoop() {
        int rate = 16000;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
            rec.startRecording();
        } catch (Exception e) { clapThread = null; return; }
        short[] buf = new short[1024];   // ~64 ms
        double piso = 300;
        long ultima = 0, cooldown = 0;
        try {
            while (clapThread == Thread.currentThread() && !Thread.interrupted()) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;
                if (listening || (tts != null && tts.isSpeaking())) { ultima = 0; continue; }
                int pico = 0; double soma = 0; int cruz = 0;
                for (int i = 0; i < n; i++) {
                    int v = Math.abs(buf[i]);
                    if (v > pico) pico = v;
                    soma += (double) buf[i] * buf[i];
                    if (i > 0 && ((buf[i] >= 0) != (buf[i - 1] >= 0))) cruz++;
                }
                double rms = Math.sqrt(soma / n);
                boolean palma = pico > Math.max(piso * 6, 6000) && (double) cruz / n > 0.10;
                if (!palma) piso = piso * 0.97 + rms * 0.03;   // ruído ambiente se adapta
                long agora = System.currentTimeMillis();
                if (palma && agora > cooldown) {
                    long dt = agora - ultima;
                    if (ultima > 0 && dt > 150 && dt < 800) {   // clap-clap
                        ultima = 0;
                        cooldown = agora + 2500;
                        js("window.onClap&&onClap()");
                    } else if (dt > 150) {
                        ultima = agora;
                    }
                }
            }
        } finally {
            try { rec.stop(); } catch (Exception ignored) {}
            rec.release();
        }
    }

    // ---------------------------------------------------------------- ponte com a página
    private class Bridge {

        /** Conversa com a IA: tenta cada provedor/chave guardado até um responder. */
        @JavascriptInterface
        public void ai(String id, String messagesJson, int maxTokens) {
            new Thread(() -> {
                JSONArray provs = provedores();
                StringBuilder erros = new StringBuilder();
                for (int i = 0; i < provs.length(); i++) {
                    JSONObject p = provs.optJSONObject(i);
                    if (p == null || URL_FIXA(p.optString("nome")) == null) continue;
                    try { p.put("url", URL_FIXA(p.optString("nome"))); } catch (Exception ignored) {}
                    JSONArray keys = p.optJSONArray("keys");
                    for (int k = 0; keys != null && k < keys.length(); k++) {
                        try {
                            JSONObject body = new JSONObject();
                            body.put("model", p.optString("model"));
                            body.put("messages", new JSONArray(messagesJson));
                            body.put("max_tokens", Math.max(64, Math.min(maxTokens, 4000)));
                            body.put("temperature", 0.6);
                            JSONObject h = new JSONObject();
                            h.put("Content-Type", "application/json");
                            h.put("Authorization", "Bearer " + keys.getString(k));
                            String[] r = request("POST", p.optString("url"), h, body.toString(), 45000);
                            if (!"200".equals(r[0])) { erros.append(p.optString("nome")).append(' ').append(r[0]).append("; "); continue; }
                            String txt = new JSONObject(r[1]).getJSONArray("choices").getJSONObject(0)
                                    .getJSONObject("message").optString("content", "");
                            if (!txt.trim().isEmpty()) {
                                js("kemyAiCb(" + JSONObject.quote(id) + ",true," + JSONObject.quote(txt) + ","
                                        + JSONObject.quote(p.optString("nome")) + ")");
                                return;
                            }
                        } catch (Exception e) {
                            erros.append(p.optString("nome")).append(": ").append(e.getClass().getSimpleName()).append("; ");
                        }
                    }
                }
                String msg = provs.length() == 0 ? "nenhuma chave configurada" : erros.toString();
                js("kemyAiCb(" + JSONObject.quote(id) + ",false," + JSONObject.quote(msg) + ",\"\")");
            }).start();
        }

        @JavascriptInterface
        public void http(String id, String method, String url, String headersJson, String body) {
            new Thread(() -> {
                try {
                    String[] r = request(method, url, new JSONObject(headersJson == null || headersJson.isEmpty() ? "{}" : headersJson), body, 20000);
                    cbHttp(id, Integer.parseInt(r[0]), r[1]);
                } catch (Exception e) { cbHttp(id, 0, ""); }
            }).start();
        }

        /** Fala com o PC pareado (endereço e chave do aparelho ficam aqui no nativo). */
        @JavascriptInterface
        public void pc(String id, String method, String path, String body) {
            new Thread(() -> {
                String base = prefs.getString("pc_url", "");
                if (base.isEmpty()) { cbHttp(id, 0, ""); return; }
                try {
                    JSONObject h = new JSONObject();
                    h.put("Content-Type", "application/json");
                    h.put("X-Kemy-Token", prefs.getString("pc_token", ""));
                    String[] r = request(method, base + path, h, body, "/m/keys".equals(path) ? 90000 : "/m/tts".equals(path) ? 6000 : 25000);
                    cbHttp(id, Integer.parseInt(r[0]), r[1]);
                } catch (Exception e) { cbHttp(id, 0, ""); }
            }).start();
        }

        // ---------------- atualização do app (link oficial fixo) ----------------
        private static final String REL = "https://github.com/edul0/kimyai/releases/download/mobile-latest/";

        @JavascriptInterface
        public int appVersion() {
            try {
                return (int) (Build.VERSION.SDK_INT >= 28
                        ? getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode()
                        : getPackageManager().getPackageInfo(getPackageName(), 0).versionCode);
            } catch (Exception e) { return 0; }
        }

        /** Versão publicada (número) — o JS compara com appVersion(). */
        @JavascriptInterface
        public void checkUpdate(String id) {
            new Thread(() -> {
                try {
                    String[] r = request("GET", REL + "version.txt", new JSONObject(), null, 15000);
                    cbHttp(id, Integer.parseInt(r[0]), r[1].trim());
                } catch (Exception e) { cbHttp(id, 0, ""); }
            }).start();
        }

        /** Baixa o APK novo e abre o instalador do Android (seus dados ficam se a assinatura for a mesma). */
        @JavascriptInterface
        public void installUpdate(String id) {
            new Thread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                        runOnUiThread(() -> startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()))));
                        cbHttp(id, 403, "permita instalar atualizações da Kemy e toque de novo");
                        return;
                    }
                    File dir = new File(getCacheDir(), "atualizacao");
                    dir.mkdirs();
                    File apk = new File(dir, "KemyMobile.apk");
                    HttpURLConnection c = (HttpURLConnection) new URL(REL + "KemyMobile.apk").openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(60000);
                    int st = c.getResponseCode();
                    if (st != 200) { cbHttp(id, st, "não achei a versão nova"); return; }
                    try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(apk)) {
                        byte[] buf = new byte[65536];
                        int n;
                        long total = 0;
                        while ((n = in.read(buf)) > 0 && total < 200_000_000L) { out.write(buf, 0, n); total += n; }
                    }
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, "com.kemy.app.arquivos", apk);
                    Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> startActivity(i));
                    cbHttp(id, 200, "ok");
                } catch (Exception e) { cbHttp(id, 0, "falhou: " + e.getClass().getSimpleName()); }
            }).start();
        }

        /** Liga o PC pela rede (Wake-on-LAN): 'pacote mágico' com o MAC do PC, em broadcast na rede de casa. */
        @JavascriptInterface
        public boolean wol(String mac) {
            if (mac == null || !mac.matches("([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}")) return false;
            new Thread(() -> {
                try {
                    String[] p = mac.split("[:-]");
                    byte[] m = new byte[6];
                    for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(p[i], 16);
                    byte[] pkt = new byte[6 + 16 * 6];
                    for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xff;
                    for (int i = 6; i < pkt.length; i += 6) System.arraycopy(m, 0, pkt, i, 6);
                    try (DatagramSocket ds = new DatagramSocket()) {
                        ds.setBroadcast(true);
                        for (String alvo : new String[]{"255.255.255.255"}) {
                            for (int porta : new int[]{9, 7}) {
                                for (int k = 0; k < 3; k++)
                                    ds.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName(alvo), porta));
                            }
                        }
                        String base = prefs.getString("pc_url", "");
                        if (!base.isEmpty()) {   // também direto pro último IP conhecido do PC
                            String host = Uri.parse(base).getHost();
                            if (host != null && redePrivada(host))
                                ds.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName(host), 9));
                        }
                    }
                } catch (Exception ignored) {}
            }).start();
            return true;
        }

        /** Abre o controle remoto (tela nova, cheia e deitada) do PC pareado. */
        @JavascriptInterface
        public boolean openRemote() {
            String base = prefs.getString("pc_url", ""), tok = prefs.getString("pc_token", "");
            if (base.isEmpty() || tok.isEmpty()) return false;
            String topico = prefs.getString("relay_topic", "");
            new Thread(() -> {
                // mesmo Wi-Fi (ou Tailscale)? abre a página do PC. Senão, vai pela internet (sem Tailscale).
                boolean perto = false;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(base + "/m/relay").openConnection();
                    c.setConnectTimeout(1500);
                    c.setReadTimeout(2000);
                    c.setRequestProperty("X-Kemy-Token", tok);
                    perto = c.getResponseCode() > 0;
                    c.disconnect();
                } catch (Exception ignored) { }
                Intent i = new Intent(MainActivity.this, RemoteActivity.class).putExtra("base", base).putExtra("token", tok);
                if (!perto) {
                    if (topico.isEmpty()) {
                        runOnUiThread(() -> android.widget.Toast.makeText(MainActivity.this,
                                "PC fora do alcance. Sincronize 1x no mesmo Wi-Fi do PC pra liberar o acesso pela internet.",
                                android.widget.Toast.LENGTH_LONG).show());
                        return;
                    }
                    i.putExtra("internet", true).putExtra("topico", topico);
                }
                runOnUiThread(() -> startActivity(i));
            }).start();
            return true;
        }

        private long ultimaBusca = 0;

        /** O PC mudou de endereço (roteador trocou o IP / outra porta)? Procura ele na rede de casa e atualiza
         *  sozinho, sem parear de novo. Só aceita quem responder com a chave deste celular. */
        @JavascriptInterface
        public void pcAchar(String id) {
            new Thread(() -> {
                String tok = prefs.getString("pc_token", ""), antigo = prefs.getString("pc_url", "");
                if (tok.isEmpty() || System.currentTimeMillis() - ultimaBusca < 120_000) { cbHttp(id, 0, ""); return; }
                try {   // só no Wi-Fi: no 4G o "endereço privado" é da operadora, não da sua casa
                    android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                    android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
                    if (nc == null || !nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) { cbHttp(id, 0, ""); return; }
                } catch (Exception e) { cbHttp(id, 0, ""); return; }
                ultimaBusca = System.currentTimeMillis();
                java.util.List<String> redes = new java.util.ArrayList<>();
                try {
                    for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                        if (!ni.isUp() || ni.isLoopback()) continue;
                        for (InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                            if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) {
                                String ip = a.getHostAddress();
                                redes.add(ip.substring(0, ip.lastIndexOf('.') + 1));
                            }
                        }
                    }
                } catch (Exception ignored) { }
                if (redes.isEmpty()) { cbHttp(id, 0, ""); return; }
                // desafio: manda só um número aleatório + um apelido da chave (hash). A chave NUNCA sai do celular;
                // só aceita o endereço de quem devolver HMAC(chave, número) certinho.
                final String kid, nonce;
                final javax.crypto.spec.SecretKeySpec chaveHmac;
                try {
                    java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                    byte[] hk = md.digest(("kemy-kid-v1|" + tok).getBytes(StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    for (byte x : hk) sb.append(String.format("%02x", x));
                    kid = sb.substring(0, 12);
                    byte[] rnd = new byte[24];
                    new java.security.SecureRandom().nextBytes(rnd);
                    nonce = Base64.encodeToString(rnd, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
                    chaveHmac = new javax.crypto.spec.SecretKeySpec(tok.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
                } catch (Exception e) { cbHttp(id, 0, ""); return; }
                java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(48);
                java.util.concurrent.atomic.AtomicReference<String> achou = new java.util.concurrent.atomic.AtomicReference<>("");
                java.util.List<String> alvos = new java.util.ArrayList<>();
                try {   // tenta primeiro o IP antigo em outras portas (a Kemy às vezes sobe na 8801/8802)
                    String h = Uri.parse(antigo).getHost();
                    if (h != null) for (int p = 8800; p <= 8802; p++) alvos.add("http://" + h + ":" + p);
                } catch (Exception ignored) { }
                for (String r : redes) for (int i = 1; i < 255; i++) for (int p = 8800; p <= 8802; p++) alvos.add("http://" + r + i + ":" + p);
                for (String base : alvos) {
                    pool.execute(() -> {
                        if (!achou.get().isEmpty()) return;
                        try {
                            HttpURLConnection c = (HttpURLConnection) new URL(base + "/m/eco?k=" + kid + "&n=" + nonce).openConnection();
                            c.setConnectTimeout(350);
                            c.setReadTimeout(1500);
                            if (c.getResponseCode() == 200) {
                                byte[] buf = new byte[512];
                                int lidos;
                                try (InputStream in = c.getInputStream()) { lidos = in.read(buf); }
                                String h = lidos > 0 ? new JSONObject(new String(buf, 0, lidos, StandardCharsets.UTF_8)).optString("h", "") : "";
                                // o PC assina o endereço onde a conexão chegou: tem que ser EXATAMENTE o que perguntamos
                                URL ub = new URL(base);
                                javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                                mac.init(chaveHmac);
                                byte[] hb = mac.doFinal(("kemy-eco|" + nonce + "|" + ub.getHost() + ":" + ub.getPort())
                                        .getBytes(StandardCharsets.UTF_8));
                                StringBuilder sh = new StringBuilder();
                                for (byte x : hb) sh.append(String.format("%02x", x));
                                if (java.security.MessageDigest.isEqual(h.getBytes(StandardCharsets.UTF_8),
                                        sh.toString().getBytes(StandardCharsets.UTF_8)))
                                    achou.compareAndSet("", base);
                            }
                            c.disconnect();
                        } catch (Exception ignored) { }
                    });
                }
                pool.shutdown();
                try { pool.awaitTermination(25, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                pool.shutdownNow();
                String base = achou.get();
                if (!base.isEmpty()) prefs.edit().putString("pc_url", base).apply();
                cbHttp(id, base.isEmpty() ? 404 : 200, base);
            }).start();
        }

        /** Liga/desliga a "estação de casa" neste aparelho (o que fica em casa ligado na tomada). */
        @JavascriptInterface
        public String estacao(boolean on) {
            if (on && (prefs.getString("casa_chave", "").isEmpty() || prefs.getString("pc_mac", "").isEmpty()))
                return "sincronize com o PC primeiro (mesmo Wi-Fi)";
            prefs.edit().putBoolean("estacao", on).apply();
            Intent s = new Intent(MainActivity.this, EstacaoService.class);
            if (on) {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);
                try {   // sem economia de bateria matando a estação
                    android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (Build.VERSION.SDK_INT >= 23 && !pm.isIgnoringBatteryOptimizations(getPackageName()))
                        runOnUiThread(() -> startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName()))));
                } catch (Exception ignored) { }
            } else {
                stopService(s);
            }
            return "ok";
        }

        @JavascriptInterface
        public boolean estacaoOn() { return prefs.getBoolean("estacao", false); }

        /** Liga/desliga os avisos do PC como notificação (mesmo com o app fechado). */
        @JavascriptInterface
        public String avisos(boolean on) {
            if (on && prefs.getString("casa_chave", "").isEmpty()) return "sincronize com o PC primeiro (mesmo Wi-Fi)";
            prefs.edit().putBoolean("avisos", on).apply();
            Intent s = new Intent(MainActivity.this, AvisosService.class);
            if (on) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    runOnUiThread(() -> ActivityCompat.requestPermissions(MainActivity.this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41));
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);
            } else {
                stopService(s);
            }
            return "ok";
        }

        @JavascriptInterface
        public boolean avisosOn() { return prefs.getBoolean("avisos", false); }

        /** Pede pra estação de casa ligar o PC (funciona de qualquer lugar). Responde quando a estação confirmar;
         *  as próximas etapas ("ligou"/"sem_resposta") chegam por window.kemyCasa(etapa). */
        @JavascriptInterface
        public void acordarPc(String id) {
            new Thread(() -> {
                String topico = prefs.getString("casa_topico", ""), segredo = prefs.getString("casa_chave", "");
                if (!Casa.topicoOk(topico) || segredo.isEmpty()) { cbHttp(id, 412, "sem_casa"); return; }
                String mid = Casa.novoId(), resp = "kemy-r-" + Casa.novoId();
                long desde = System.currentTimeMillis() / 1000 - 2;
                try {
                    Casa.publicar(topico, Casa.fechar(segredo, mid, new JSONObject().put("acao", "acordar")
                            .put("ts", System.currentTimeMillis() / 1000).put("resp", resp)));
                } catch (Exception e) { cbHttp(id, 0, "sem_internet"); return; }
                boolean respondeu = false;
                long fim = System.currentTimeMillis() + 180_000;
                while (System.currentTimeMillis() < fim) {
                    HttpURLConnection c = null;
                    try {
                        c = (HttpURLConnection) new URL(Casa.NTFY + resp + "/json?since=" + desde).openConnection();
                        c.setConnectTimeout(10000);
                        c.setReadTimeout(respondeu ? 170_000 : 25_000);
                        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                            String linha;
                            while ((linha = r.readLine()) != null) {
                                JSONObject ev = new JSONObject(linha);
                                if (!"message".equals(ev.optString("event"))) continue;
                                desde = ev.optLong("time", desde);
                                Object[] a = Casa.abrir(segredo, ev.optString("message"));
                                if (a == null || !mid.equals(a[0])) continue;
                                String etapa = ((JSONObject) a[1]).optString("etapa");
                                if (!respondeu) { respondeu = true; cbHttp(id, 200, etapa); }
                                else runOnUiThread(() -> web.evaluateJavascript("window.kemyCasa&&kemyCasa(" + JSONObject.quote(etapa) + ")", null));
                                if (!"enviado".equals(etapa)) return;
                            }
                        }
                    } catch (java.net.SocketTimeoutException e) {
                        if (!respondeu) { cbHttp(id, 504, "estacao_offline"); return; }
                    } catch (Exception e) {
                        try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
                    } finally {
                        if (c != null) c.disconnect();
                    }
                }
                if (!respondeu) cbHttp(id, 504, "estacao_offline");
            }).start();
        }

        /** O PC está alcançável pela internet? (ele liberou e mandou a caixa de entrada na última sincronização) */
        @JavascriptInterface
        public boolean temRelay() { return Casa.topicoOk(prefs.getString("relay_topic", "")) && !prefs.getString("pc_token", "").isEmpty(); }

        /** Pedido de texto pro PC PELA INTERNET (fora do Wi-Fi de casa): cifrado com a chave deste aparelho,
         *  vai pela caixa de entrada do PC no ntfy; a resposta volta cifrada num tópico aleatório só desta conversa. */
        @JavascriptInterface
        public void pcNet(String id, String txt, String cid, String titulo) {
            new Thread(() -> {
                String topico = prefs.getString("relay_topic", ""), tok = prefs.getString("pc_token", "");
                if (!Casa.topicoOk(topico) || tok.isEmpty()) { cbHttp(id, 412, ""); return; }
                try {
                    java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
                    byte[] chave = sha.digest(("kemy-relay-v1|" + tok).getBytes(StandardCharsets.UTF_8));
                    StringBuilder hex = new StringBuilder();
                    for (byte b : java.security.MessageDigest.getInstance("SHA-256").digest(("kemy-kid-v1|" + tok).getBytes(StandardCharsets.UTF_8)))
                        hex.append(String.format(Locale.ROOT, "%02x", b));
                    String kid = hex.substring(0, 12), mid = Casa.novoId(), resp = "kemy-r-" + Casa.novoId();
                    byte[] aad = (kid + "." + mid).getBytes(StandardCharsets.UTF_8);
                    JSONObject corpo = new JSONObject().put("tipo", "ask").put("text", txt).put("cid", cid).put("title", titulo)
                            .put("ts", System.currentTimeMillis() / 1000).put("resp", resp);
                    byte[] iv = new byte[12];
                    new java.security.SecureRandom().nextBytes(iv);
                    javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                    c.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(chave, "AES"), new javax.crypto.spec.GCMParameterSpec(128, iv));
                    c.updateAAD(aad);
                    byte[] ct = c.doFinal(zip(corpo.toString().getBytes(StandardCharsets.UTF_8)));
                    byte[] tudo = new byte[12 + ct.length];
                    System.arraycopy(iv, 0, tudo, 0, 12);
                    System.arraycopy(ct, 0, tudo, 12, ct.length);
                    String b64 = Base64.encodeToString(tudo, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
                    int n = (b64.length() + 3399) / 3400;
                    if (n > 8) { cbHttp(id, 413, ""); return; }
                    long desde = System.currentTimeMillis() / 1000 - 2;
                    for (int i = 0; i < n; i++)
                        Casa.publicar(topico, "K1." + kid + "." + mid + "." + i + "." + n + "." + b64.substring(i * 3400, Math.min(b64.length(), (i + 1) * 3400)));
                    String[] partes = null;
                    long fim = System.currentTimeMillis() + 110_000;
                    while (System.currentTimeMillis() < fim) {
                        HttpURLConnection h = null;
                        try {
                            h = (HttpURLConnection) new URL(Casa.NTFY + resp + "/json?since=" + desde).openConnection();
                            h.setConnectTimeout(10000);
                            h.setReadTimeout(60000);
                            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(h.getInputStream(), StandardCharsets.UTF_8))) {
                                String linha;
                                while ((linha = r.readLine()) != null && System.currentTimeMillis() < fim) {
                                    JSONObject ev = new JSONObject(linha);
                                    if (!"message".equals(ev.optString("event"))) continue;
                                    desde = Math.max(desde, ev.optLong("time", desde));
                                    String[] p = ev.optString("message").split("\\.");
                                    if (p.length != 6 || !"K1".equals(p[0]) || !kid.equals(p[1]) || !mid.equals(p[2])) continue;
                                    int i = Integer.parseInt(p[3]), tot = Integer.parseInt(p[4]);
                                    if (tot < 1 || tot > 8 || i < 0 || i >= tot) continue;
                                    if (partes == null) partes = new String[tot];
                                    if (partes.length != tot) continue;
                                    partes[i] = p[5];
                                    boolean completo = true;
                                    for (String x : partes) completo &= x != null;
                                    if (!completo) continue;
                                    byte[] b = Base64.decode(android.text.TextUtils.join("", partes), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
                                    javax.crypto.Cipher d = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                                    d.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(chave, "AES"), new javax.crypto.spec.GCMParameterSpec(128, b, 0, 12));
                                    d.updateAAD(aad);
                                    JSONObject j = new JSONObject(new String(unzip(d.doFinal(b, 12, b.length - 12)), StandardCharsets.UTF_8));
                                    Object rr = j.opt("r");
                                    cbHttp(id, j.optInt("st", 200), rr == null ? "{}" : rr.toString());
                                    return;
                                }
                            }
                        } catch (java.net.SocketTimeoutException e) {
                            // sem novidade ainda: escuta de novo até o prazo
                        } finally {
                            if (h != null) h.disconnect();
                        }
                    }
                    cbHttp(id, 504, "");
                } catch (Exception e) {
                    cbHttp(id, 0, "");
                }
            }).start();
        }

        /** Guarda a caixa de entrada do PC (ntfy) pra conectar o controle remoto pela internet. */
        @JavascriptInterface
        public void pcRelay(String id) {
            new Thread(() -> {
                String base = prefs.getString("pc_url", "");
                if (base.isEmpty()) { cbHttp(id, 0, ""); return; }
                try {
                    JSONObject h = new JSONObject();
                    h.put("X-Kemy-Token", prefs.getString("pc_token", ""));
                    String[] r = request("GET", base + "/m/relay", h, null, 8000);
                    JSONObject d = new JSONObject(r[1]);
                    String t = d.optString("topico", "");
                    if (t.matches("kemy-[\\w-]{20,40}")) prefs.edit().putString("relay_topic", t).apply();
                    else prefs.edit().remove("relay_topic").apply();   // PC desligou o acesso pela internet
                    JSONObject casa = d.optJSONObject("casa");   // segredo da casa: pra ligar o PC de longe
                    if (casa != null && Casa.topicoOk(casa.optString("topico")) && casa.optString("chave").length() >= 20)
                        prefs.edit().putString("casa_topico", casa.optString("topico"))
                                .putString("casa_chave", casa.optString("chave")).apply();
                    if (Casa.macOk(d.optString("mac"))) prefs.edit().putString("pc_mac", d.optString("mac")).apply();
                    cbHttp(id, Integer.parseInt(r[0]), t.isEmpty() ? "" : "ok");
                } catch (Exception e) { cbHttp(id, 0, ""); }
            }).start();
        }

        /** Um quadro da tela do PC (controle remoto) em base64 — a chave do aparelho fica aqui no nativo. */
        @JavascriptInterface
        public void pcFrame(String id, int largura, int qualidade) {
            new Thread(() -> {
                String base = prefs.getString("pc_url", "");
                if (base.isEmpty()) { cbHttp(id, 0, ""); return; }
                try {
                    URL u = new URL(base + "/rc/frame?w=" + largura + "&q=" + qualidade);
                    if (!redePrivada(u.getHost())) { cbHttp(id, 0, ""); return; }
                    HttpURLConnection c = (HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(15000);
                    c.setRequestProperty("X-Kemy-Token", prefs.getString("pc_token", ""));
                    int st = c.getResponseCode();
                    InputStream in = st >= 400 ? c.getErrorStream() : c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    if (in != null) {
                        byte[] buf = new byte[16384];
                        int n, total = 0;
                        while ((n = in.read(buf)) > 0 && total < 6_000_000) { out.write(buf, 0, n); total += n; }
                        in.close();
                    }
                    cbHttp(id, st, st == 200 ? Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) : out.toString("UTF-8"));
                } catch (Exception e) { cbHttp(id, 0, ""); }
            }).start();
        }

        @JavascriptInterface
        public void pcPair(String id, String url, String pin) {
            new Thread(() -> {
                try {
                    String base = url.replaceAll("/+$", "");
                    JSONObject h = new JSONObject();
                    h.put("Content-Type", "application/json");
                    String[] r = request("POST", base + "/pair", h, new JSONObject().put("pin", pin).toString(), 15000);
                    JSONObject d = new JSONObject(r[1]);
                    if (d.has("token")) {
                        prefs.edit().putString("pc_url", base).putString("pc_token", d.getString("token")).apply();
                        cbHttp(id, 200, "{\"token\":\"ok\"}");   // a chave real nunca vai pro JavaScript
                    } else {
                        cbHttp(id, 200, r[1]);
                    }
                } catch (Exception e) { cbHttp(id, 0, "{\"error\":\"Não achei o PC nesse endereço (mesmo Wi-Fi?)\"}"); }
            }).start();
        }

        /** Traz as chaves de IA do PC (você confirma na tela do PC). Ficam só no nativo. */
        @JavascriptInterface
        public void importKeys(String id) {
            new Thread(() -> {
                try {
                    String base = prefs.getString("pc_url", "");
                    JSONObject h = new JSONObject();
                    h.put("Content-Type", "application/json");
                    h.put("X-Kemy-Token", prefs.getString("pc_token", ""));
                    String[] r = request("POST", base + "/m/keys", h, "{}", 90000);
                    JSONObject d = new JSONObject(r[1]);
                    if (!d.has("providers")) { cbHttp(id, 200, r[1]); return; }
                    JSONArray in = d.getJSONArray("providers"), out = new JSONArray();
                    List<String> nomes = new ArrayList<>();
                    for (int i = 0; i < in.length(); i++) {
                        JSONObject p = in.getJSONObject(i);
                        String url = URL_FIXA(p.optString("nome"));   // endereço NUNCA vem do PC
                        JSONArray ks = p.optJSONArray("keys");
                        String modelo = p.optString("model", "");
                        if (url == null || ks == null || ks.length() == 0 || !modelo.matches("[\\w./:-]{1,80}")) continue;
                        out.put(new JSONObject().put("nome", p.optString("nome")).put("url", url)
                                .put("model", modelo).put("keys", ks));
                        nomes.add(p.optString("nome"));
                    }
                    mesclarManuais(out);
                    prefs.edit().putString("provs", out.toString()).apply();
                    cbHttp(id, 200, new JSONObject().put("ok", new JSONArray(nomes)).toString());
                } catch (Exception e) { cbHttp(id, 0, "{\"error\":\"Não consegui falar com o PC\"}"); }
            }).start();
        }

        @JavascriptInterface
        public void setKey(String prov, String key) {
            try {
                JSONObject manual = new JSONObject(prefs.getString("manual", "{}"));
                manual.put(prov, key.trim());
                prefs.edit().putString("manual", manual.toString()).apply();
                JSONArray out = new JSONArray();
                JSONArray atuais = provedores();
                for (int i = 0; i < atuais.length(); i++) {
                    JSONObject p = atuais.getJSONObject(i);
                    if (!p.optBoolean("manual")) out.put(p);
                }
                mesclarManuais(out);
                prefs.edit().putString("provs", out.toString()).apply();
            } catch (Exception ignored) {}
        }

        private void mesclarManuais(JSONArray out) throws Exception {
            JSONObject manual = new JSONObject(prefs.getString("manual", "{}"));
            if (!manual.optString("groq").isEmpty()) {
                out.put(new JSONObject().put("nome", "groq").put("manual", true)
                        .put("url", "https://api.groq.com/openai/v1/chat/completions")
                        .put("model", "llama-3.3-70b-versatile").put("keys", new JSONArray().put(manual.getString("groq"))));
            }
            if (!manual.optString("gemini").isEmpty()) {
                out.put(new JSONObject().put("nome", "gemini").put("manual", true)
                        .put("url", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")
                        .put("model", "gemini-2.5-flash").put("keys", new JSONArray().put(manual.getString("gemini"))));
            }
        }

        @JavascriptInterface
        public String providers() {
            JSONArray out = new JSONArray();
            JSONArray p = provedores();
            for (int i = 0; i < p.length(); i++) out.put(p.optJSONObject(i).optString("nome"));
            return out.toString();
        }

        @JavascriptInterface
        public String pcInfo() {
            try { return new JSONObject().put("url", prefs.getString("pc_url", "")).toString(); }
            catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface
        public void listen() {
            runOnUiThread(() -> {
                try {
                    if (!SpeechRecognizer.isRecognitionAvailable(MainActivity.this)) {
                        js("onVoiceErr('sem reconhecimento de voz neste aparelho')");
                        return;
                    }
                    if (recognizer == null) {
                        recognizer = SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
                        recognizer.setRecognitionListener(new RecognitionListener() {
                            public void onResults(Bundle b) {
                                listening = false;
                                ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                                js("onVoice(" + JSONObject.quote(r != null && !r.isEmpty() ? r.get(0) : "") + ")");
                            }
                            public void onError(int e) { listening = false; js("onVoiceErr(" + e + ")"); }
                            public void onReadyForSpeech(Bundle b) {}
                            public void onBeginningOfSpeech() {}
                            public void onRmsChanged(float v) {}
                            public void onBufferReceived(byte[] b) {}
                            public void onEndOfSpeech() {}
                            public void onPartialResults(Bundle b) {}
                            public void onEvent(int t, Bundle b) {}
                        });
                    }
                    Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR");
                    listening = true;
                    recognizer.startListening(i);
                } catch (Exception e) {
                    listening = false;
                    js("onVoiceErr('falha no microfone')");
                }
            });
        }

        /** Tom e velocidade da voz do celular, iguais ao estilo escolhido no PC (ex.: Fofa = mais aguda). */
        @JavascriptInterface
        public void setTom(float tom, float vel) {
            float t = Math.max(0.5f, Math.min(2f, tom)), v = Math.max(0.5f, Math.min(2f, vel));
            prefs.edit().putFloat("tts_tom", t).putFloat("tts_vel", v).apply();
            if (ttsOk) { tts.setPitch(t); tts.setSpeechRate(v); }
        }

        @JavascriptInterface
        public void speak(String text) {
            if (ttsOk && text != null) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kemy");
        }

        /** [{"nome","rotulo","atual"}] — vozes pt-BR do aparelho pra escolher nos ajustes. */
        @JavascriptInterface
        public String vozes() {
            JSONArray a = new JSONArray();
            if (!ttsOk) return a.toString();
            String atual = "";
            try { atual = tts.getVoice() != null ? tts.getVoice().getName() : ""; } catch (Exception ignored) { }
            int i = 1;
            for (android.speech.tts.Voice v : vozesPt()) {
                try {
                    String q = v.getQuality() >= android.speech.tts.Voice.QUALITY_VERY_HIGH ? "ótima"
                            : v.getQuality() >= android.speech.tts.Voice.QUALITY_HIGH ? "boa" : "simples";
                    a.put(new JSONObject().put("nome", v.getName())
                            .put("rotulo", "Voz " + (i++) + " · " + q + (v.isNetworkConnectionRequired() ? " · precisa de internet" : ""))
                            .put("atual", v.getName().equals(atual)));
                } catch (Exception ignored) { }
                if (i > 12) break;
            }
            return a.toString();
        }

        @JavascriptInterface
        public void setVoz(String nome) {
            prefs.edit().putString("tts_voz", nome == null ? "" : nome).apply();
            runOnUiThread(() -> {
                escolherVoz(nome);
                if (ttsOk) tts.speak("Oi! Essa é a minha voz aqui no celular. Gostou?", TextToSpeech.QUEUE_FLUSH, null, "amostra");
            });
        }

        @JavascriptInterface
        public void stopSpeak() {
            if (ttsOk) tts.stop();
        }

        @JavascriptInterface
        public void setClap(boolean on) {
            clapWanted = on;
            runOnUiThread(() -> { if (on) startClap(); else stopClap(); });
        }

        /** Agenda um lembrete com notificação (quandoMs = horário em milissegundos). */
        @JavascriptInterface
        public boolean lembrete(int id, long quandoMs, String texto) {
            try {
                if (quandoMs < System.currentTimeMillis() + 5000 || texto == null || texto.isEmpty()) return false;
                LembreteReceiver.criarCanal(MainActivity.this);
                Intent i = new Intent(MainActivity.this, LembreteReceiver.class).putExtra("texto", texto).putExtra("id", id);
                PendingIntent pi = PendingIntent.getBroadcast(MainActivity.this, id, i,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quandoMs, pi);   // dispara mesmo com o app fechado
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void openUrl(String url) {
            if (url != null && url.startsWith("https://")) runOnUiThread(() -> abrirFora(url));
        }

        /** Abre um app INSTALADO: tenta os pacotes conhecidos e depois procura pelo nome que aparece na tela inicial.
         *  Devolve o nome do app aberto, ou "" se não achou. */
        @JavascriptInterface
        public String abrirApp(String pacotes, String nome) {
            try {
                android.content.pm.PackageManager pm = getPackageManager();
                Intent alvo = null;
                String rotulo = "";
                for (String pk : (pacotes == null ? "" : pacotes).split(",")) {
                    pk = pk.trim();
                    if (!pk.matches("[\\w.]{3,120}")) continue;
                    Intent i = pm.getLaunchIntentForPackage(pk);
                    if (i != null) {
                        alvo = i;
                        try { rotulo = pm.getApplicationLabel(pm.getApplicationInfo(pk, 0)).toString(); } catch (Exception ignored) {}
                        break;
                    }
                }
                if (alvo == null && nome != null && nome.trim().length() >= 2) {
                    String busca = normaliza(nome);
                    Intent m = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                    int melhor = 0;
                    for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(m, 0)) {
                        String lb = ri.loadLabel(pm).toString(), n = normaliza(lb);
                        int nota = n.equals(busca) ? 3 : busca.length() < 3 ? 0 : n.startsWith(busca) ? 2 : n.contains(busca) ? 1 : 0;
                        if (nota > melhor) {
                            melhor = nota;
                            rotulo = lb;
                            alvo = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                                    .setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
                        }
                    }
                }
                if (alvo == null) return "";
                alvo.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                final Intent fim = alvo;
                runOnUiThread(() -> { try { startActivity(fim); } catch (Exception ignored) {} });
                return rotulo.isEmpty() ? nome : rotulo;
            } catch (Exception e) {
                return "";
            }
        }
    }
}
