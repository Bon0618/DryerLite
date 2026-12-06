package com.bon.dryer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * '추가 정보'(코스 등)용 비공식 ThinQ v2 연결.
 * ThinQ 앱이 쓰는 서버에 붙는다. 공개 프로젝트 ha-smartthinq-sensors(wideq)의 방식을 따랐다.
 * LG는 이 서버를 5분보다 자주 조회하는 계정을 24시간 막기 때문에 조회 간격을 강제한다.
 * 비밀번호는 저장하지 않고, 로그인 뒤 받은 갱신 토큰만 저장한다.
 */
final class V2 {
    static final long MIN_INTERVAL_MS = 5 * 60_000L;    // 수동 조회 최소 간격
    static final long AUTO_INTERVAL_MS = 6 * 60_000L;   // 자동 조회 최소 간격

    private static final String GATEWAY_URL = "https://route.lgthinq.com:46030/v1/service/application/gateway-uri";
    private static final String EMP_SESS_URL = "https://emp-oauth.lgecloud.com/emp/oauth2/token/empsession";
    private static final String API_KEY = "VGhpblEyLjAgU0VSVklDRQ==";
    private static final String DEFAULT_CLIENT_ID = "c713ea8e50f657534ff8b9d373dfebfc2ed70b88285c26b8ade49868c0b164d9";
    private static final String APPLICATION_KEY = "6V1V8H2BN5P9ZQGOI5DAQ92YZBDO3EK9";
    private static final String CLIENT_ID = "LGAO221A02";
    private static final String OAUTH_CLIENT_KEY = "LGAO722A02";
    private static final String OAUTH_SECRET_KEY = "c053c2a6ddeb7ad97cb0eed0dcb31cf8";
    private static final String SVC_CODE = "SVC202";
    private static final String AUTH_PATH = "/oauth/1.0/oauth2/token";
    private static final String USER_INFO = "/users/profile";

    static final class V2Exception extends Exception {
        V2Exception(String m) { super(m); }
    }

    /** 화면에 보여줄 한 줄 정보 */
    static final class Item {
        final String label, value;
        Item(String l, String v) { label = l; value = v; }
    }

    private final Context ctx;
    private final SharedPreferences sp;
    private final String country, language;

    V2(Context c) {
        ctx = c.getApplicationContext();
        sp = ctx.getSharedPreferences("v2", Context.MODE_PRIVATE);
        country = new Prefs(ctx).country();
        language = "KR".equals(country) ? "ko-KR" : "en-US";
    }

    // ------------------------------------------------------------------ 상태

    boolean loggedIn() { return !sp.getString("refresh", "").isEmpty(); }
    String account() { return sp.getString("account", ""); }
    long lastFetch() { return sp.getLong("lastFetch", 0); }
    long waitMs() { return Math.max(0, lastFetch() + MIN_INTERVAL_MS - System.currentTimeMillis()); }
    boolean fetchedForRun() { return sp.getBoolean("fetchedForRun", false); }
    void fetchedForRun(boolean v) { sp.edit().putBoolean("fetchedForRun", v).apply(); }
    String cachedItems() { return sp.getString("items", ""); }
    long cachedAt() { return sp.getLong("itemsAt", 0); }
    boolean cachedWhileRunning() { return sp.getBoolean("itemsRunning", false); }

    void logout() {
        sp.edit().clear().apply();
        File[] fs = ctx.getFilesDir().listFiles();
        if (fs != null) for (File f : fs) if (f.getName().startsWith("v2_")) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    // ------------------------------------------------------------------ 로그인

    void login(String username, String password) throws Exception {
        addSecret(username);
        try {
            login0(username, password);
            log("로그인 성공");
        } catch (Exception e) {
            log("로그인 실패: " + e.getClass().getSimpleName() + " " + e.getMessage());
            throw e;
        }
    }

    private void login0(String username, String password) throws Exception {
        log("로그인 시작 (국가 " + country + ", 언어 " + language + ")");
        JSONObject gw = gateway();
        log("gateway: empSpxUri=" + gw.optString("empSpxUri") + ", empTermsUri=" + gw.optString("empTermsUri")
                + ", thinq2Uri=" + gw.optString("thinq2Uri") + ", empUri=" + gw.optString("empUri")
                + ", uris=" + (gw.optJSONObject("uris") == null ? "없음" : gw.optJSONObject("uris").toString()));
        String spx = slash(gw.getString("empSpxUri"));
        String terms = slash(gw.getString("empTermsUri"));

        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json");
        h.put("X-Application-Key", APPLICATION_KEY);
        h.put("X-Client-App-Key", CLIENT_ID);
        h.put("X-Lge-Svccode", "SVC709");
        h.put("X-Device-Type", "M01");
        h.put("X-Device-Platform", "ADR");
        h.put("X-Device-Language-Type", "IETF");
        h.put("X-Device-Publish-Flag", "Y");
        h.put("X-Device-Country", country);
        h.put("X-Device-Language", language);
        h.put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        h.put("Accept-Language", "en-US,en;q=0.9");

        // 1) preLogin: 비밀번호 SHA-512 → 서버 암호화 값
        Map<String, String> pre = new LinkedHashMap<>();
        pre.put("user_auth2", sha512(password));
        pre.put("log_param", "login request / user_id : " + username
                + " / third_party : null / svc_list : SVC202,SVC710 / 3rd_service : ");
        JSONObject preRes = new JSONObject(http("preLogin", "POST", join(spx, "preLogin"), h, form(pre)));
        if (!preRes.has("encrypted_pw")) throw new V2Exception("로그인 준비에 실패했어요");
        h.put("X-Signature", preRes.optString("signature"));
        h.put("X-Timestamp", preRes.optString("tStamp"));

        // 2) 계정 세션
        Map<String, String> sess = new LinkedHashMap<>();
        sess.put("user_auth2", preRes.getString("encrypted_pw"));
        sess.put("password_hash_prameter_flag", "Y");
        sess.put("svc_list", "SVC202,SVC710");
        JSONObject acc = new JSONObject(http("account", "POST", join(terms, "emp/v2.0/account/session/" + enc(username)), h, form(sess)));
        if (!acc.has("account") || acc.has("error")) {
            JSONObject e = acc.optJSONObject("error");
            String code = e == null ? "" : e.optString("code");
            String msg = e == null ? "" : e.optString("message");
            if (code.contains("MS.001.03") || msg.toLowerCase(Locale.ROOT).contains("password")) {
                throw new V2Exception("아이디 또는 비밀번호가 맞지 않아요");
            }
            throw new V2Exception("LG 로그인에 실패했어요" + (code.isEmpty() ? "" : " (" + code + ")")
                    + (msg.isEmpty() ? "" : "\n" + msg));
        }
        JSONObject account = acc.getJSONObject("account");

        // 3) 서명용 비밀키
        JSONObject sk = new JSONObject(http("searchKey", "GET", join(spx, "searchKey?key_name=OAUTH_SECRETKEY&sever_type=OP"), null, null));
        String secret = sk.getString("returnData");

        // 4) 토큰 발급
        Map<String, String> emp = new LinkedHashMap<>();
        emp.put("account_type", account.optString("userIDType"));
        emp.put("client_id", CLIENT_ID);
        emp.put("country_code", account.optString("country"));
        emp.put("username", account.optString("userID"));
        String body = form(emp);
        String ts = lgDate();
        String sig = hmacSha1("/emp/oauth2/token/empsession?" + body + "\n" + ts, secret);
        Map<String, String> eh = new LinkedHashMap<>();
        eh.put("lgemp-x-app-key", OAUTH_CLIENT_KEY);
        eh.put("lgemp-x-date", ts);
        eh.put("lgemp-x-session-key", account.optString("loginSessionID"));
        eh.put("lgemp-x-signature", sig);
        eh.put("Accept", "application/json");
        eh.put("X-Device-Type", "M01");
        eh.put("X-Device-Platform", "ADR");
        eh.put("Content-Type", "application/x-www-form-urlencoded");
        JSONObject tok = new JSONObject(http("empsession", "POST", EMP_SESS_URL, eh, body));
        if (tok.optInt("status", -1) != 1 || tok.optString("refresh_token").isEmpty()) {
            throw new V2Exception("로그인 토큰을 받지 못했어요");
        }
        String oauth = oauthBase(gw, tok);
        sp.edit()
                .putString("refresh", tok.getString("refresh_token"))
                .putString("access", tok.optString("access_token"))
                .putLong("accessExp", System.currentTimeMillis() + (tok.optLong("expires_in", 3600) - 60) * 1000L)
                .putString("oauth", oauth)
                .putString("thinq2", slash(gw.getString("thinq2Uri")))
                .putString("account", username)
                .remove("userNo")
                .apply();
        userNo();
    }

    /** wideq와 같이 게이트웨이의 empOauthBaseUri를 쓰고, 없을 때만 다른 값을 쓴다 */
    private static String oauthBase(JSONObject gw, JSONObject tok) {
        String o = "";
        JSONObject uris = gw.optJSONObject("uris");
        if (uris != null) o = uris.optString("empOauthBaseUri", "");
        if (o.isEmpty()) o = gw.optString("empOauthBaseUri", "");
        if (o.isEmpty()) o = tok.optString("oauth2_backend_url", "");
        if (o.isEmpty()) o = gw.optString("empUri", "");
        log("oauth base = " + o);
        return o;
    }

    private JSONObject gateway() throws Exception {
        JSONObject r = new JSONObject(http("gateway", "GET", GATEWAY_URL, thinqHeaders(null, null), null));
        if (!"0000".equals(r.optString("resultCode"))) throw new V2Exception("LG 서버 연결에 실패했어요 (" + r.optString("resultCode") + ")");
        return r.getJSONObject("result");
    }

    private String accessToken() throws Exception {
        String a = sp.getString("access", "");
        if (!a.isEmpty() && System.currentTimeMillis() < sp.getLong("accessExp", 0)) return a;
        String refresh = sp.getString("refresh", "");
        if (refresh.isEmpty()) throw new V2Exception("추가 정보 로그인이 필요해요");
        Map<String, String> d = new LinkedHashMap<>();
        d.put("grant_type", "refresh_token");
        d.put("refresh_token", refresh);
        String body = form(d);
        String ts = lgDate();
        String sig = hmacSha1(AUTH_PATH + "?" + body + "\n" + ts, OAUTH_SECRET_KEY);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-lge-appkey", CLIENT_ID);
        h.put("x-lge-oauth-signature", sig);
        h.put("x-lge-oauth-date", ts);
        h.put("Accept", "application/json");
        h.put("Content-Type", "application/x-www-form-urlencoded");
        String res;
        try {
            res = http("token", "POST", join(sp.getString("oauth", ""), AUTH_PATH), h, body);
        } catch (HttpError e) {
            if (e.code == 400 || e.code == 401) {
                sp.edit().remove("refresh").remove("access").apply();
                throw new V2Exception("추가 정보 로그인이 만료됐어요. 다시 로그인해 주세요.");
            }
            throw e;
        }
        JSONObject j = new JSONObject(res);
        a = j.getString("access_token");
        sp.edit().putString("access", a)
                .putLong("accessExp", System.currentTimeMillis() + (j.optLong("expires_in", 3600) - 60) * 1000L)
                .apply();
        return a;
    }

    private String userNo() throws Exception {
        String u = sp.getString("userNo", "");
        if (!u.isEmpty()) return u;
        String ts = lgDate();
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json");
        h.put("Authorization", "Bearer " + accessToken());
        h.put("X-Lge-Svccode", SVC_CODE);
        h.put("X-Application-Key", APPLICATION_KEY);
        h.put("lgemp-x-app-key", CLIENT_ID);
        h.put("X-Device-Type", "M01");
        h.put("X-Device-Platform", "ADR");
        h.put("x-lge-oauth-date", ts);
        h.put("x-lge-oauth-signature", hmacSha1(USER_INFO + "\n" + ts, OAUTH_SECRET_KEY));
        JSONObject j = new JSONObject(http("profile", "GET", join(sp.getString("oauth", ""), USER_INFO), h, null));
        JSONObject acc = j.optJSONObject("account");
        if (j.optInt("status", -1) != 1 || acc == null) throw new V2Exception("사용자 정보를 받지 못했어요");
        u = acc.optString("userNo");
        // 클라이언트 ID: 사용자 번호 + 시각의 SHA-256 (wideq와 동일)
        String cid = sha256(u + new SimpleDateFormat("yyyyMMddHHmmss", Locale.US) {{
            setTimeZone(TimeZone.getTimeZone("UTC"));
        }}.format(new Date()));
        sp.edit().putString("userNo", u).putString("clientId", cid).apply();
        return u;
    }

    private Map<String, String> thinqHeaders(String access, String userNo) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json");
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("x-api-key", API_KEY);
        h.put("x-client-id", sp.getString("clientId", DEFAULT_CLIENT_ID));
        h.put("x-country-code", country);
        h.put("x-language-code", language);
        h.put("x-message-id", UUID.randomUUID().toString());
        h.put("x-service-code", SVC_CODE);
        h.put("x-service-phase", "OP");
        h.put("x-thinq-app-level", "PRD");
        h.put("x-thinq-app-os", "ANDROID");
        h.put("x-thinq-app-type", "NUTS");
        h.put("x-thinq-app-ver", "5.0.1200");
        if (access != null) h.put("x-emp-token", access);
        if (userNo != null) h.put("x-user-no", userNo);
        return h;
    }

    // ------------------------------------------------------------------ 추가 정보

    /**
     * 대시보드를 한 번 조회해 건조기의 코스 등 추가 정보를 만든다.
     * @param force true면 수동(5분 간격), false면 자동(6분 간격)
     */
    List<Item> fetch(String preferAlias, boolean force, boolean running) throws Exception {
        addSecret(account());
        try {
            List<Item> r = fetch0(preferAlias, force, running);
            log("추가 정보 " + r.size() + "개 받음");
            return r;
        } catch (Exception e) {
            log("추가 정보 실패: " + e.getClass().getSimpleName() + " " + e.getMessage());
            throw e;
        }
    }

    private List<Item> fetch0(String preferAlias, boolean force, boolean running) throws Exception {
        long since = System.currentTimeMillis() - lastFetch();
        if (since < (force ? MIN_INTERVAL_MS : AUTO_INTERVAL_MS)) {
            throw new V2Exception("LG 차단을 피하려고 5분에 한 번만 받아요. "
                    + Math.max(1, (MIN_INTERVAL_MS - since + 59_999) / 60_000) + "분 뒤에 다시 시도해 주세요.");
        }
        String access = accessToken();
        String user = userNo();
        sp.edit().putLong("lastFetch", System.currentTimeMillis()).apply();
        JSONObject r = new JSONObject(http("dashboard", "GET", join(sp.getString("thinq2", ""), "service/application/dashboard"),
                thinqHeaders(access, user), null));
        String code = r.optString("resultCode");
        if (!"0000".equals(code)) {
            if ("0102".equals(code) || "0110".equals(code)) {
                sp.edit().remove("access").apply();
                throw new V2Exception("LG 인증이 만료됐어요. 잠시 후 다시 시도하거나 다시 로그인해 주세요.");
            }
            if ("9006".equals(code) || "9012".equals(code)) {
                sp.edit().remove("userNo").apply();   // 다음엔 새 클라이언트 ID로
                throw new V2Exception("LG가 이 방식의 접속을 거부했어요 (" + code + "). 나중에 다시 시도해 주세요.");
            }
            throw new V2Exception("LG 서버 오류 (" + code + ")");
        }
        JSONObject result = r.optJSONObject("result");
        JSONArray items = result == null ? null : result.optJSONArray("item");
        if (items == null) throw new V2Exception("기기 목록을 받지 못했어요");

        JSONObject dev = null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject d = items.optJSONObject(i);
            if (d == null) continue;
            int t = d.optInt("deviceType", 0);
            if (t != 202 && t != 222 && t != 223) continue;
            if (dev == null) dev = d;
            if (preferAlias != null && preferAlias.equals(d.optString("alias"))) { dev = d; break; }
        }
        if (dev == null) throw new V2Exception("이 계정에서 건조기를 찾지 못했어요");
        if (!"thinq2".equalsIgnoreCase(dev.optString("platformType", "thinq2"))) {
            throw new V2Exception("이 건조기는 구형(ThinQ1) 방식이라 추가 정보를 지원하지 않아요");
        }

        JSONObject snapAll = dev.optJSONObject("snapshot");
        if (snapAll == null) throw new V2Exception("건조기 상태 정보가 없어요");
        JSONObject snap = snapAll.optJSONObject("washerDryer");
        if (dev.optInt("deviceType") == 223 || snap == null) {
            JSONObject s2 = snapAll.optJSONObject("dryer");
            if (s2 != null) snap = s2;
        }
        if (snap == null) snap = snapAll;

        JSONObject model = loadJson(dev.optString("modelJsonUri", dev.optString("modelJsonUrl", "")));
        if (model.optJSONObject("dryer") != null && model.optJSONObject("dryer").has("MonitoringValue")) {
            model = model.getJSONObject("dryer");
        }
        Map<String, String> lang = new java.util.HashMap<>();
        addLang(lang, loadJson(dev.optString("langPackProductTypeUri", dev.optString("langPackProductTypeUrl", ""))));
        addLang(lang, loadJson(dev.optString("langPackModelUri", dev.optString("langPackModelUrl", ""))));

        List<Item> out = describe(model, snap, lang);
        JSONArray save = new JSONArray();
        for (Item it : out) save.put(new JSONArray().put(it.label).put(it.value));
        sp.edit().putString("items", save.toString())
                .putLong("itemsAt", System.currentTimeMillis())
                .putBoolean("itemsRunning", running)
                .apply();
        return out;
    }

    static List<Item> parseCached(String s) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONArray p = a.getJSONArray(i);
                out.add(new Item(p.getString(0), p.getString(1)));
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static List<Item> describe(JSONObject model, JSONObject snap, Map<String, String> lang) {
        List<Item> out = new ArrayList<>();
        JSONObject mv = model.optJSONObject("MonitoringValue");
        JSONObject cfg = model.optJSONObject("Config");
        if (mv == null) mv = new JSONObject();
        if (cfg == null) cfg = new JSONObject();

        // 코스
        String courseKey = refKey(mv, cfg, new String[]{"courseType"}, new String[]{"Course", "APCourse", "course"});
        String course = refName(model, mv, snap, courseKey, lang);
        if (course != null) out.add(new Item("코스", course));
        // 스마트/다운로드 코스
        String smartKey = refKey(mv, cfg, new String[]{"smartCourseType", "downloadedCourseType"}, new String[]{"SmartCourse"});
        String smart = refName(model, mv, snap, smartKey, lang);
        if (smart != null && !smart.equals(course)) out.add(new Item("다운로드 코스", smart));
        // 그 밖의 설정값
        String[][] enums = {
                {"진행 단계", "processState"},
                {"건조 정도", "dryLevel"},
                {"온도", "tempControl"},
                {"온도", "temp"},
                {"절약 모드", "ecoHybrid"},
        };
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (String[] e : enums) {
            if (used.contains(e[0])) continue;
            String v = enumName(mv, snap, e[1], lang);
            if (v != null) { out.add(new Item(e[0], v)); used.add(e[0]); }
        }
        if (out.isEmpty()) out.add(new Item("정보", "이 건조기에서는 추가 정보를 찾지 못했어요"));
        return out;
    }

    private static String refKey(JSONObject mv, JSONObject cfg, String[] cfgKeys, String[] fallback) {
        for (String k : cfgKeys) {
            String v = cfg.optString(k, "");
            if (!v.isEmpty() && mv.has(v)) return v;
        }
        for (String k : fallback) if (mv.has(k)) return k;
        return null;
    }

    private static String refName(JSONObject model, JSONObject mv, JSONObject snap, String key, Map<String, String> lang) {
        if (key == null || !snap.has(key)) return null;
        String val = String.valueOf(snap.opt(key));
        if (val.isEmpty() || "NOT_SELECTED".equals(val) || "-".equals(val)) return null;
        JSONObject def = mv.optJSONObject(key);
        String ref = def == null ? null : def.optString("ref", null);
        JSONObject table = ref == null ? null : model.optJSONObject(ref);
        JSONObject entry = table == null ? null : table.optJSONObject(val);
        if (entry == null) return pretty(val);
        String name = entry.optString("name", entry.optString("label", ""));
        String text = name.isEmpty() ? null : lang.get(name);
        if (text != null) return clean(text);
        String comment = entry.optString("_comment", "");
        if (!comment.isEmpty()) return comment;
        return pretty(name.isEmpty() ? val : name);
    }

    private static String enumName(JSONObject mv, JSONObject snap, String key, Map<String, String> lang) {
        if (!snap.has(key)) return null;
        String val = String.valueOf(snap.opt(key));
        if (val.isEmpty() || val.contains("NOT_SELECTED") || val.contains("NO_")) return null;
        JSONObject def = mv.optJSONObject(key);
        JSONObject map = def == null ? null : def.optJSONObject("valueMapping");
        JSONObject e = map == null ? null : map.optJSONObject(val);
        String label = e == null ? "" : e.optString("label", "");
        if (label.contains("NOT_SELECTED") || label.endsWith("_NO_W")) return null;
        String text = label.isEmpty() ? null : lang.get(label);
        if (text != null) return clean(text);
        return pretty(label.isEmpty() ? val : label);
    }

    private static String clean(String s) {
        return s.replace("\n", " ").trim();
    }

    /** "@WM_DRY27_COURSE_TOWELS_W" 같은 코드를 읽을 수 있게 */
    private static String pretty(String code) {
        String s = code.startsWith("@") ? code.substring(1) : code;
        s = s.replaceAll("^(WM|CP|DR)_(DRY\\d*_|TERM_)?(COURSE_|OPTION_|STATE_)?", "")
                .replaceAll("_W$", "").replace('_', ' ').trim();
        return s.isEmpty() ? code : s;
    }

    private static void addLang(Map<String, String> out, JSONObject j) {
        JSONObject pack = j.optJSONObject("pack");
        if (pack == null) return;
        Iterator<String> it = pack.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = pack.opt(k);
            if (v instanceof String) out.put(k, (String) v);
        }
    }

    /** 모델 정보·언어팩은 바뀌지 않으니 파일로 보관해 두고 다시 받지 않는다 */
    private JSONObject loadJson(String url) {
        if (url == null || url.isEmpty()) return new JSONObject();
        File f = new File(ctx.getFilesDir(), "v2_" + sha256(url).substring(0, 24) + ".json");
        try {
            if (f.exists()) return new JSONObject(readAll(new FileInputStream(f)));
        } catch (Exception ignored) { }
        try {
            String s = http("model", "GET", url, null, null);
            if (s.startsWith("﻿")) s = s.substring(1);
            JSONObject j = new JSONObject(s);
            try (FileOutputStream fo = new FileOutputStream(f)) {
                fo.write(s.getBytes(StandardCharsets.UTF_8));
            }
            return j;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    // ------------------------------------------------------------------ HTTP·암호 도우미

    static final class HttpError extends IOException {
        final int code;
        HttpError(int code, String body) {
            super("HTTP " + code + (body == null ? "" : ": " + body));
            this.code = code;
        }
    }

    private static String http(String step, String method, String url, Map<String, String> headers, String body) throws IOException {
        long t0 = System.currentTimeMillis();
        try {
            String r = http0(method, url, headers, body, step);
            return r;
        } catch (IOException e) {
            log(step + " " + method + " " + url + " → 실패: " + e.getClass().getSimpleName() + " " + e.getMessage()
                    + " (" + (System.currentTimeMillis() - t0) + "ms)");
            throw e;
        }
    }

    private static String http0(String method, String url, Map<String, String> headers, String body, String step) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String s = in == null ? "" : readAll(in);
            if ("model".equals(step)) {
                log(step + " " + method + " " + url + " → " + code + " (" + s.length() + "자)");
            } else if ("dashboard".equals(step)) {
                log(step + " " + method + " " + url + " → " + code + " " + summarizeDashboard(s));
            } else {
                log(step + " " + method + " " + url + " → " + code + " " + (s.length() > 400 ? s.substring(0, 400) + "…" : s));
            }
            if (code >= 400) {
                // 오류 본문이 JSON이면 호출한 쪽이 해석하도록 그대로 돌려준다
                if (s.trim().startsWith("{") && (s.contains("\"error\"") || s.contains("resultCode"))) return s;
                throw new HttpError(code, s.length() > 200 ? s.substring(0, 200) : s);
            }
            return s;
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = is.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        }
    }

    /** 파이썬 urlencode(quote_plus)와 같은 결과 */
    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("*", "%2A").replace("%7E", "~");
        } catch (Exception e) {
            return s;
        }
    }

    private static String form(Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    private static String slash(String s) { return s.endsWith("/") ? s : s + "/"; }

    /** 파이썬 urljoin과 같은 규칙(RFC 3986)으로 주소를 합친다. "/x"는 호스트 바로 아래로 간다. */
    private static String join(String base, String rel) {
        try {
            return java.net.URI.create(base).resolve(rel).toString();
        } catch (Exception e) {
            return base + rel;
        }
    }

    private static String lgDate() {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss '+0000'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String hmacSha1(String msg, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return android.util.Base64.encodeToString(mac.doFinal(msg.getBytes(StandardCharsets.UTF_8)), android.util.Base64.NO_WRAP);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static String sha512(String s) throws Exception {
        return hex(MessageDigest.getInstance("SHA-512").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    private static String sha256(String s) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    // ------------------------------------------------------------------ 로그 (개인정보 가림)

    private static final java.util.ArrayDeque<String> LOG = new java.util.ArrayDeque<>();
    private static final java.util.Set<String> SECRETS = new java.util.HashSet<>();
    private static final String[] SECRET_KEYS = {
            "access_token", "refresh_token", "encrypted_pw", "signature", "tStamp", "loginSessionID",
            "userID", "userNo", "user_no", "userId", "returnData", "user_auth2", "email", "displayUserID",
            "userNickName", "userName", "phoneNo", "birthday", "x-emp-token", "macAddress", "ssid",
            "deviceId", "homeId", "jsessionId", "id_token"};

    /** 로그에서 가릴 문자열(아이디 등)을 등록한다 */
    static synchronized void addSecret(String s) {
        if (s == null || s.length() < 3) return;
        SECRETS.add(s);
        SECRETS.add(enc(s));
        int at = s.indexOf('@');
        if (at > 0) SECRETS.add(s.substring(0, at));
    }

    static String mask(String s) {
        if (s == null) return "";
        synchronized (V2.class) {
            for (String sec : SECRETS) if (sec.length() >= 3) s = s.replace(sec, "＊＊＊");
        }
        for (String k : SECRET_KEYS) {
            s = s.replaceAll("(\"" + k + "\"\\s*:\\s*)\"[^\"]*\"", "$1\"＊＊＊\"");
            s = s.replaceAll("(\"" + k + "\"\\s*:\\s*)(\\d+)", "$1＊＊＊");
        }
        s = s.replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}", "＊＊＊@＊＊＊");
        s = s.replaceAll("[A-Za-z0-9._%+-]+%40[A-Za-z0-9.-]+", "＊＊＊%40＊＊＊");
        return s;
    }

    static synchronized void log(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        LOG.addLast(t + " " + mask(line));
        while (LOG.size() > 80) LOG.removeFirst();
    }

    static synchronized String logText(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("[DryerLite 추가 정보 로그]\n");
        try {
            sb.append("앱 ").append(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName);
        } catch (Exception ignored) { }
        sb.append(" / Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" / ").append(new Prefs(c).country()).append("\n");
        if (LOG.isEmpty()) sb.append("(기록 없음)\n");
        for (String l : LOG) sb.append(l).append('\n');
        return sb.toString();
    }

    private static String summarizeDashboard(String s) {
        try {
            JSONObject j = new JSONObject(s);
            JSONObject r = j.optJSONObject("result");
            JSONArray items = r == null ? null : r.optJSONArray("item");
            StringBuilder sb = new StringBuilder("resultCode=" + j.optString("resultCode"));
            if (items != null) {
                sb.append(" 기기 ").append(items.length()).append("대:");
                for (int i = 0; i < items.length(); i++) {
                    JSONObject d = items.optJSONObject(i);
                    if (d == null) continue;
                    sb.append(" [type=").append(d.optInt("deviceType")).append(", ").append(d.optString("platformType"))
                            .append(", model=").append(d.optString("modelName"));
                    JSONObject snap = d.optJSONObject("snapshot");
                    if (snap != null) {
                        sb.append(", snapshot키=");
                        Iterator<String> it = snap.keys();
                        while (it.hasNext()) sb.append(it.next()).append(' ');
                    }
                    sb.append(']');
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return s.length() > 300 ? s.substring(0, 300) + "…" : s;
        }
    }

    static String friendly(Throwable t) {
        if (t instanceof V2Exception) return t.getMessage();
        if (t instanceof java.net.UnknownHostException || t instanceof java.net.SocketTimeoutException
                || t instanceof java.net.ConnectException) return "인터넷 연결을 확인해 주세요.";
        if (t instanceof HttpError) return "LG 서버가 요청을 거부했어요 (HTTP " + ((HttpError) t).code + "). 설정 > 추가 정보 로그 복사로 자세한 내용을 볼 수 있어요.";
        if (t instanceof org.json.JSONException) return "LG 서버 응답을 해석하지 못했어요";
        return "추가 정보를 받지 못했어요: " + t.getClass().getSimpleName();
    }
}
