package com.bon.dryer;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * LG 계정 로그인 페이지를 앱 안에서 연다.
 * 아이디·비밀번호는 LG 페이지에 직접 입력되고, 이 앱은 로그인 뒤 돌아오는 주소(토큰)만 받는다.
 */
public class LoginActivity extends Activity {
    static final String EXTRA_URL = "url";
    static final String EXTRA_CALLBACK = "callback";
    static final String EXTRA_RESULT = "result";

    private WebView web;
    private String callback;
    private boolean done;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String url = getIntent().getStringExtra(EXTRA_URL);
        callback = getIntent().getStringExtra(EXTRA_CALLBACK);
        if (url == null || callback == null) { finish(); return; }

        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int bg = night ? 0xFF111214 : 0xFFF4F5F8;
        int text = night ? 0xFFECEDEF : 0xFF17181A;
        int accent = night ? 0xFF8C9EFF : 0xFF3D5AFE;
        float d = getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) (16 * d), (int) (12 * d), (int) (8 * d), (int) (12 * d));
        TextView title = new TextView(this);
        title.setText("LG 계정 로그인");
        title.setTextColor(text);
        title.setTextSize(18);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView cancel = new TextView(this);
        cancel.setText("취소");
        cancel.setTextColor(accent);
        cancel.setTextSize(15);
        cancel.setPadding((int) (12 * d), (int) (6 * d), (int) (12 * d), (int) (6 * d));
        cancel.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        bar.addView(cancel);
        root.addView(bar);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        root.addView(pb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (3 * d)));

        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setSupportMultipleWindows(false);
        CookieManager.getInstance().setAcceptCookie(true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                pb.setProgress(p);
                pb.setVisibility(p >= 100 ? View.INVISIBLE : View.VISIBLE);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (check(u)) return true;
                // http(s)가 아닌 앱 전용 주소는 열지 않는다
                return !(u.startsWith("http://") || u.startsWith("https://"));
            }

            @Override
            public void onPageStarted(WebView v, String u, Bitmap f) {
                check(u);
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        V2.log("로그인 페이지 열기");
        web.loadUrl(url);
    }

    /** 로그인 결과 주소로 돌아왔는지 확인 */
    private boolean check(String u) {
        if (done || u == null) return false;
        String base = u.contains("?") ? u.substring(0, u.indexOf('?')) : u;
        boolean hit = base.equals(callback) || base.endsWith("/login/iabClose")
                || (u.contains("refresh_token=") && u.contains("iabClose"));
        if (!hit) return false;
        done = true;
        V2.log("로그인 페이지 → 결과 주소 도착");
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, u));
        finish();
        return true;
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) { web.stopLoading(); web.destroy(); }
        super.onDestroy();
    }
}
