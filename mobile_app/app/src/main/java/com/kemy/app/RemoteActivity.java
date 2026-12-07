package com.kemy.app;

import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONObject;

/** Controle remoto do PC em tela cheia e deitado. Sem ponte nativa: só a página /rc do SEU PC. */
public class RemoteActivity extends AppCompatActivity {
    private boolean injetou = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String base = getIntent().getStringExtra("base");
        String token = getIntent().getStringExtra("token");
        if (base == null || token == null) { finish(); return; }
        final String host = Uri.parse(base).getHost();
        WebView web = new WebView(this);
        setContentView(web);
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return !host.equals(req.getUrl().getHost());   // só navega dentro do próprio PC
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!injetou) {   // entrega a chave do aparelho só pra página do PC pareado
                    injetou = true;
                    v.evaluateJavascript("if(localStorage.getItem('kemy_tok')!==" + JSONObject.quote(token) + "){localStorage.setItem('kemy_tok',"
                            + JSONObject.quote(token) + ");location.reload();}", null);
                }
            }
        });
        web.loadUrl(base + "/rc");
    }
}
