package com.kemy.app;

import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

/** Controle remoto do PC em tela cheia e deitado. Sem ponte nativa.
 *  - Perto do PC (mesmo Wi-Fi/Tailscale): abre a página /rc do SEU PC.
 *  - Longe (internet, sem Tailscale): abre a mesma página guardada no app (https://appassets.androidplatform.net),
 *    que combina a conexão com o PC por mensagens cifradas e recebe o vídeo direto do PC (WebRTC). */
public class RemoteActivity extends AppCompatActivity {
    private static final String ASSETS_HOST = "appassets.androidplatform.net";
    private boolean injetou = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String base = getIntent().getStringExtra("base");
        String token = getIntent().getStringExtra("token");
        final boolean internet = getIntent().getBooleanExtra("internet", false);
        final String topico = getIntent().getStringExtra("topico");
        if (base == null || token == null || (internet && topico == null)) { finish(); return; }
        final String host = internet ? ASSETS_HOST : Uri.parse(base).getHost();
        final WebViewAssetLoader assets = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        WebView web = new WebView(this);
        setContentView(web);
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return !host.equals(req.getUrl().getHost());   // só navega dentro do próprio PC / da página do app
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                return internet ? assets.shouldInterceptRequest(req.getUrl()) : null;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!injetou) {   // entrega a chave do aparelho só pra página do PC pareado (ou a do próprio app)
                    injetou = true;
                    String js = "var m=false;"
                            + "if(localStorage.getItem('kemy_tok')!==" + JSONObject.quote(token) + "){localStorage.setItem('kemy_tok',"
                            + JSONObject.quote(token) + ");m=true;}";
                    if (internet) {
                        js += "if(localStorage.getItem('kemy_relay')!==" + JSONObject.quote(topico) + "){localStorage.setItem('kemy_relay',"
                                + JSONObject.quote(topico) + ");m=true;}";
                    }
                    v.evaluateJavascript(js + "if(m)location.reload();", null);
                }
            }
        });
        web.loadUrl(internet ? "https://" + ASSETS_HOST + "/assets/rc.html" : base + "/rc");
    }
}
