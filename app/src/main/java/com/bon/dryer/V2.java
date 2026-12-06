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
    static final long BLOCK_BACKOFF_MS = 6 * 3600_000L;   // LG가 거절(9006/9012)하면 6시간 쉰다
    long blockedUntil() { return sp.getLong("blockedUntil", 0); }
    long waitMs() {
        long now = System.currentTimeMillis();
        return Math.max(0, Math.max(lastFetch() + MIN_INTERVAL_MS, blockedUntil()) - now);
    }
    boolean fetchedForRun() { return sp.getBoolean("fetchedForRun", false); }
    void fetchedForRun(boolean v) { sp.edit().putBoolean("fetchedForRun", v).apply(); }
    String cachedItems() { return sp.getString("items", ""); }
    long cachedAt() { return sp.getLong("itemsAt", 0); }
    boolean cachedWhileRunning() { return sp.getBoolean("itemsRunning", false); }

    void logout() {
        sp.edit().clear().apply();
        File[] fs = ctx.getFilesDir().listFiles();
        if (fs != null) for (File f : fs) if (f.getName().startsWith("v2")) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    // ------------------------------------------------------------------ 로그인 (LG 로그인 페이지)

    private static final String EMP_REDIRECT_URL = "lgaccount.lgsmartthinq:/";

    /** LG 로그인 페이지 주소를 만든다. 로그인이 끝나면 callback() 주소로 돌아온다. (네트워크 필요) */
    String loginUrl() throws Exception {
        log("로그인 페이지 준비 (국가 " + country + ", 언어 " + language + ")");
        JSONObject gw = gateway();
        String spx = slash(gw.getString("empSpxUri"));
        String callback = join(spx, "login/iabClose");
        java.net.URI su = java.net.URI.create(join(spx, "login/signIn"));
        String host = "us.m.lgaccount.com" + (su.getPort() > 0 ? ":" + su.getPort() : "");
        Map<String, String> q = new LinkedHashMap<>();
        q.put("country", country);
        q.put("language", language);
        q.put("client_id", CLIENT_ID);
        q.put("svc_list", SVC_CODE);
        q.put("svc_integrated", "Y");
        q.put("show_thirdparty_login", "LGE,MYLG,GGL,AMZ,FBK,APPL");
        q.put("division", "ha");
        q.put("callback_url", callback);
        q.put("oauth2State", UUID.randomUUID().toString().replace("-", ""));
        q.put("show_select_country", "N");
        String url = su.getScheme() + "://" + host + su.getRawPath() + "?" + form(q);
        sp.edit().putString("pendingCallback", callback)
                .putString("pendingOauth", oauthBase(gw, new JSONObject()))
                .putString("pendingThinq2", slash(gw.getString("thinq2Uri")))
                .putString("pendingThinq1", slash(gw.optString("thinq1Uri", "")))
                .apply();
        log("로그인 페이지: " + su.getScheme() + "://" + host + su.getRawPath() + " / 돌아올 주소: " + callback);
        return url;
    }

    String callbackPrefix() { return sp.getString("pendingCallback", "login/iabClose"); }

    /** 로그인 페이지가 돌려준 주소에서 토큰을 꺼낸다 */
    void loginWithCallback(String url) throws Exception {
        try {
            Map<String, String> p = query(url);
            log("로그인 결과 주소의 항목: " + p.keySet());
            String oauth = p.containsKey("oauth2_backend_url") && !p.get("oauth2_backend_url").isEmpty()
                    ? p.get("oauth2_backend_url") : sp.getString("pendingOauth", "");
            SharedPreferences.Editor e = sp.edit()
                    .putString("oauth", oauth)
                    .putString("thinq2", sp.getString("pendingThinq2", ""))
                    .putString("thinq1", sp.getString("pendingThinq1", ""))
                    .remove("userNo").remove("access");
            if (p.containsKey("refresh_token")) {
                e.putString("refresh", p.get("refresh_token"));
                if (p.containsKey("access_token")) {
                    e.putString("access", p.get("access_token"))
                            .putLong("accessExp", System.currentTimeMillis() + 50 * 60_000L);
                }
                e.apply();
            } else if (p.containsKey("code")) {
                e.apply();
                Map<String, String> d = new LinkedHashMap<>();
                d.put("code", p.get("code"));
                d.put("grant_type", "authorization_code");
                d.put("redirect_uri", EMP_REDIRECT_URL);
                JSONObject j = new JSONObject(tokenRequest(d));
                if (j.optString("refresh_token").isEmpty()) throw new V2Exception("로그인 토큰을 받지 못했어요");
                sp.edit().putString("refresh", j.getString("refresh_token"))
                        .putString("access", j.optString("access_token"))
                        .putLong("accessExp", System.currentTimeMillis() + (j.optLong("expires_in", 3600) - 60) * 1000L)
                        .apply();
            } else {
                throw new V2Exception("로그인 결과에 토큰이 없어요. 로그를 복사해 알려주세요.");
            }
            String u = userNo();
            if (p.containsKey("user_number") && u.isEmpty()) sp.edit().putString("userNo", p.get("user_number")).apply();
            sp.edit().putString("account", "LG 계정").remove("pendingCallback").apply();
            log("로그인 성공");
        } catch (Exception ex) {
            log("로그인 실패: " + ex.getClass().getSimpleName() + " " + ex.getMessage());
            sp.edit().remove("refresh").remove("access").apply();
            throw ex;
        }
    }

    static Map<String, String> query(String url) {
        Map<String, String> m = new LinkedHashMap<>();
        int qi = url.indexOf('?');
        if (qi < 0) return m;
        String q = url.substring(qi + 1);
        int hash = q.indexOf('#');
        if (hash >= 0) q = q.substring(0, hash);
        for (String kv : q.split("&")) {
            if (kv.isEmpty()) continue;
            int eq = kv.indexOf('=');
            try {
                String k = java.net.URLDecoder.decode(eq < 0 ? kv : kv.substring(0, eq), "UTF-8");
                String v = eq < 0 ? "" : java.net.URLDecoder.decode(kv.substring(eq + 1), "UTF-8");
                m.put(k, v);
            } catch (Exception ignored) { }
        }
        return m;
    }

    /** /oauth/1.0/oauth2/token 호출 (서명 포함) */
    private String tokenRequest(Map<String, String> d) throws IOException, Exception {
        String body = form(d);
        String ts = lgDate();
        String sig = hmacSha1(AUTH_PATH + "?" + body + "\n" + ts, OAUTH_SECRET_KEY);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-lge-appkey", CLIENT_ID);
        h.put("x-lge-oauth-signature", sig);
        h.put("x-lge-oauth-date", ts);
        h.put("Accept", "application/json");
        h.put("Content-Type", "application/x-www-form-urlencoded");
        return http("token", "POST", join(sp.getString("oauth", ""), AUTH_PATH), h, body);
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
        String res;
        try {
            res = tokenRequest(d);
        } catch (HttpError e) {
            if (e.code == 400 || e.code == 401) {
                sp.edit().remove("refresh").remove("access").apply();
                throw new V2Exception("추가 정보 로그인이 만료됐어요. 다시 로그인해 주세요.");
            }
            throw e;
        }
        JSONObject j = new JSONObject(res);
        if (j.optString("access_token").isEmpty()) {
            sp.edit().remove("refresh").remove("access").apply();
            throw new V2Exception("추가 정보 로그인이 만료됐어요. 다시 로그인해 주세요.");
        }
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
        long bu = blockedUntil();
        if (System.currentTimeMillis() < bu) {
            throw new V2Exception("LG가 접속을 거절해서 쉬는 중이에요. "
                    + new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date(bu)) + " 이후에 다시 받을 수 있어요.");
        }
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
                long until = System.currentTimeMillis() + BLOCK_BACKOFF_MS;
                // 다음엔 새 클라이언트 ID로 (wideq와 같은 대응), 그리고 6시간 동안 요청하지 않는다
                sp.edit().remove("userNo").putLong("blockedUntil", until).apply();
                throw new V2Exception("LG가 비공식 접속을 거절했어요 (" + code + "). 계정이 막히지 않도록 "
                        + new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date(until)) + "까지 쉬었다가 다시 받아요.");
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
        boolean v1 = !"thinq2".equalsIgnoreCase(dev.optString("platformType", "thinq2"));

        JSONObject[] ml = compactModel(dev, result);
        JSONObject model = ml[0];
        Map<String, String> lang = new java.util.HashMap<>();
        addLang(lang, new JSONObject().put("pack", ml[1]));

        JSONObject snap;
        if (v1) {
            log("구형(ThinQ1) 건조기: 모니터링 방식으로 상태를 받아요");
            snap = monitorV1(dev.optString("deviceId"), model, access, user);
        } else {
            JSONObject snapAll = dev.optJSONObject("snapshot");
            if (snapAll == null) throw new V2Exception("건조기 상태 정보가 없어요");
            snap = snapAll.optJSONObject("washerDryer");
            if (dev.optInt("deviceType") == 223 || snap == null) {
                JSONObject s2 = snapAll.optJSONObject("dryer");
                if (s2 != null) snap = s2;
            }
            if (snap == null) snap = snapAll;
        }

        List<Item> out = describe(model, snap, lang);
        JSONArray save = new JSONArray();
        for (Item it : out) save.put(new JSONArray().put(it.label).put(it.value));
        sp.edit().putString("items", save.toString())
                .putLong("itemsAt", System.currentTimeMillis())
                .putBoolean("itemsRunning", running)
                .apply();
        return out;
    }

    // ------------------------------------------------------------------ 구형(ThinQ1) 모니터링

    private String thinq1Base() throws Exception {
        String b = sp.getString("thinq1", "");
        if (b.isEmpty() || "/".equals(b)) {
            JSONObject gw = gateway();
            b = slash(gw.optString("thinq1Uri", ""));
            sp.edit().putString("thinq1", b).apply();
        }
        if (b.length() < 10) throw new V2Exception("구형 서버 주소를 받지 못했어요");
        return b;
    }

    /** 구형 서버(lgedm) 요청: 본문과 응답이 lgedmRoot로 감싸져 있다 */
    private JSONObject lgedm(String step, String path, JSONObject data, String access, String user) throws Exception {
        Map<String, String> h = thinqHeaders(access, user);
        h.put("x-thinq-security-key", "nuts_securitykey");
        String res = http(step, "POST", join(thinq1Base(), path), h, new JSONObject().put("lgedmRoot", data).toString());
        JSONObject root = new JSONObject(res).optJSONObject("lgedmRoot");
        if (root == null) throw new V2Exception("구형 서버 응답이 비어 있어요");
        String cd = root.optString("returnCd", "0000");
        if (!"0000".equals(cd)) {
            if ("0106".equals(cd)) throw new V2Exception("건조기가 꺼져 있거나 인터넷에 연결돼 있지 않아요 (0106)");
            if ("0102".equals(cd) || "0110".equals(cd)) {
                sp.edit().remove("access").apply();
                throw new V2Exception("LG 인증이 만료됐어요 (" + cd + "). 잠시 후 다시 시도해 주세요.");
            }
            throw new V2Exception("구형 서버 오류 (" + cd + " " + root.optString("returnMsg") + ")");
        }
        return root;
    }

    /** 모니터링 시작 → 결과 받기(최대 6번) → 중지. 받은 데이터를 모델 정의로 풀어 키-값으로 돌려준다 */
    private JSONObject monitorV1(String deviceId, JSONObject model, String access, String user) throws Exception {
        String workId = UUID.randomUUID().toString();
        JSONObject start = new JSONObject().put("cmd", "Mon").put("cmdOpt", "Start")
                .put("deviceId", deviceId).put("workId", workId);
        JSONObject sr = lgedm("rtiMon start", "rti/rtiMon", start, access, user);
        String wid = sr.optString("workId", workId);
        byte[] data = null;
        try {
            for (int i = 0; i < 6 && data == null; i++) {
                Thread.sleep(i == 0 ? 1500 : 2000);
                JSONObject req = new JSONObject().put("workList",
                        new JSONArray().put(new JSONObject().put("deviceId", deviceId).put("workId", wid)));
                JSONObject rr = lgedm("rtiResult", "rti/rtiResult", req, access, user);
                Object wl = rr.opt("workList");
                JSONObject w = wl instanceof JSONArray ? ((JSONArray) wl).optJSONObject(0)
                        : wl instanceof JSONObject ? (JSONObject) wl : null;
                if (w == null || !w.has("returnCode")) continue;   // 아직 준비 중
                String rc = w.optString("returnCode");
                if (!"0000".equals(rc)) {
                    if ("0106".equals(rc)) throw new V2Exception("건조기가 꺼져 있거나 인터넷에 연결돼 있지 않아요 (0106)");
                    throw new V2Exception("건조기 상태를 받지 못했어요 (" + rc + ")");
                }
                String rd = w.optString("returnData", "");
                if (!rd.isEmpty()) data = android.util.Base64.decode(rd, android.util.Base64.DEFAULT);
            }
        } finally {
            try {
                lgedm("rtiMon stop", "rti/rtiMon", new JSONObject().put("cmd", "Mon").put("cmdOpt", "Stop")
                        .put("deviceId", deviceId).put("workId", wid), access, user);
            } catch (Exception ignored) { }
        }
        if (data == null) throw new V2Exception("건조기가 상태를 보내지 않았어요. 건조기 전원이 켜져 있을 때 다시 시도해 주세요.");
        JSONObject decoded = decodeV1(model, data);
        String d = decoded.toString();
        log("받은 상태(" + data.length + "바이트): " + (d.length() > 500 ? d.substring(0, 500) + "…" : d));
        return decoded;
    }

    private static JSONObject decodeV1(JSONObject model, byte[] data) throws Exception {
        JSONObject mon = model.optJSONObject("Monitoring");
        String type = mon == null ? "" : mon.optString("type");
        JSONArray proto = mon == null ? null : mon.optJSONArray("protocol");
        log("모델 모니터링 형식: " + type);
        JSONObject out = new JSONObject();
        if ("BINARY(BYTE)".equals(type) || "BINARY(HEX)".equals(type)) {
            int[] vals;
            if ("BINARY(HEX)".equals(type)) {
                String[] parts = new String(data, StandardCharsets.UTF_8).trim().split(",");
                vals = new int[parts.length];
                for (int i = 0; i < parts.length; i++) {
                    try { vals[i] = Integer.parseInt(parts[i].trim(), 16); } catch (Exception e) { vals[i] = 0; }
                }
            } else {
                vals = new int[data.length];
                for (int i = 0; i < data.length; i++) vals[i] = data[i] & 0xFF;
            }
            if (proto != null) for (int i = 0; i < proto.length(); i++) {
                JSONObject it = proto.optJSONObject(i);
                if (it == null) continue;
                int st = it.optInt("startByte"), len = it.optInt("length", 1);
                if (st + len > vals.length) continue;
                long v = 0;
                for (int k = st; k < st + len; k++) v = (v << 8) + vals[k];
                out.put(it.optString("value"), String.valueOf(v));
            }
            return out;
        }
        // JSON 형식
        String txt = new String(data, StandardCharsets.UTF_8).trim();
        if (txt.startsWith("{")) {
            JSONObject j = new JSONObject(txt);
            if (j.optJSONObject("washerDryer") != null) return j.getJSONObject("washerDryer");
            return j;
        }
        throw new V2Exception("이 건조기의 상태 형식(" + type + ")은 아직 해석하지 못해요. 로그를 알려주세요.");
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
        if (mv == null) mv = model.optJSONObject("Value");   // 구형(ThinQ1) 모델 정의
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
                {"진행 단계", "processState"}, {"진행 단계", "ProcessState"},
                {"건조정도", "dryLevel"}, {"건조정도", "DryLevel"},
                {"온도", "tempControl"}, {"온도", "TempControl"}, {"온도", "temp"},
                {"절약건조", "ecoHybrid"}, {"절약건조", "EcoHybrid"},
        };
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (String[] e : enums) {
            if (used.contains(e[0])) continue;
            String v = enumName(mv, snap, e[1], lang);
            if (v != null) { out.add(new Item(e[0], v)); used.add(e[0]); }
        }
        // 구형: Option1~3 비트. 구김방지는 원본 앱처럼 켜짐/꺼짐으로, 나머지는 켜진 것만 표시
        Map<String, Integer> bitsOn = bitValues(mv, snap);
        String crease = null;
        for (Map.Entry<String, Integer> e : bitsOn.entrySet()) {
            String n = e.getKey();
            if (n.contains("Crease") || n.contains("Wrinkle")) crease = e.getValue() != 0 ? "켜짐" : "꺼짐";
        }
        if (crease != null) out.add(new Item("구김방지", crease));
        List<String> others = new ArrayList<>();
        for (Map.Entry<String, Integer> e : bitsOn.entrySet()) {
            String n = e.getKey();
            if (e.getValue() == 0 || n.contains("Crease") || n.contains("Wrinkle") || n.startsWith("Door")
                    || n.contains("Detergent") || n.contains("Softener") || n.contains("Remote")
                    || n.contains("Reservation") || n.contains("DelayStart")) continue;
            String label = OPTION_NAMES.get(n);
            if (label == null) {
                String t = lang.get(n);
                label = t != null ? clean(t) : n.replaceAll("([a-z])([A-Z])", "$1 $2");
            }
            if (!others.contains(label)) others.add(label);
        }
        if (!others.isEmpty()) out.add(new Item("켜진 옵션", String.join(", ", others)));
        if (out.isEmpty()) out.add(new Item("정보", "이 건조기에서는 추가 정보를 찾지 못했어요"));
        return out;
    }

    private static final Map<String, String> OPTION_NAMES = new java.util.HashMap<>();
    static {
        OPTION_NAMES.put("AntiCrease", "구김 방지");
        OPTION_NAMES.put("CreaseCare", "구김 케어");
        OPTION_NAMES.put("ChildLock", "잠금");
        OPTION_NAMES.put("DampDryBeep", "덜 마름 알림");
        OPTION_NAMES.put("DelayStart", "예약");
        OPTION_NAMES.put("Reservation", "예약");
        OPTION_NAMES.put("DoorLock", "문 잠김");
        OPTION_NAMES.put("HandIron", "다림질 쉽게");
        OPTION_NAMES.put("SelfClean", "자동 세척");
        OPTION_NAMES.put("Steam", "스팀");
        OPTION_NAMES.put("SteamSoftener", "스팀 유연");
        OPTION_NAMES.put("RemoteStart", "원격 시작");
        OPTION_NAMES.put("TurboWash", "터보워시");
        OPTION_NAMES.put("PreWash", "애벌빨래");
        OPTION_NAMES.put("MedicRinse", "헹굼+");
        OPTION_NAMES.put("EnergySaving", "절전");
        OPTION_NAMES.put("TimeDry", "시간 건조");
    }

    /** Option1~3 비트 정의를 풀어 {옵션 이름: 값}을 만든다. 정의와 원래 값은 로그에 남긴다(가전 상태라 개인정보 없음). */
    private static Map<String, Integer> bitValues(JSONObject mv, JSONObject snap) {
        Map<String, Integer> out = new LinkedHashMap<>();
        Iterator<String> keys = mv.keys();
        List<String> optKeys = new ArrayList<>();
        while (keys.hasNext()) {
            String k = keys.next();
            if (k.matches("Option\\d")) optKeys.add(k);
        }
        java.util.Collections.sort(optKeys);
        for (String k : optKeys) {
            JSONObject def = mv.optJSONObject(k);
            JSONArray bits = def == null ? null : def.optJSONArray("option");
            if (bits == null || !"bit".equalsIgnoreCase(def.optString("type"))) continue;
            long raw;
            try { raw = Long.parseLong(snap.optString(k, "0")); } catch (Exception e) { continue; }
            StringBuilder lg = new StringBuilder(k + "=" + raw + " 정의:");
            for (int i = 0; i < bits.length(); i++) {
                JSONObject b = bits.optJSONObject(i);
                if (b == null) continue;
                String name = b.optString("value");
                int start = b.optInt("startbit"), len = b.optInt("length", 1);
                int v = (int) ((raw >> start) & ((1L << len) - 1));
                lg.append(' ').append(name).append('@').append(start).append(len > 1 ? "+" + len : "").append('=').append(v);
                if (!name.isEmpty()) out.put(name, v);
            }
            log(lg.toString());
        }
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
        if (ref == null && def != null && def.optJSONArray("option") != null) {
            ref = def.optJSONArray("option").optString(0, null);   // 구형: option[0]이 참조 표 이름
        }
        JSONObject table = ref == null ? null : model.optJSONObject(ref);
        JSONObject entry = table == null ? null : table.optJSONObject(val);
        if (entry == null) return "0".equals(val) ? null : pretty(val);   // 0 = 선택 안 함
        String name = entry.optString("name", entry.optString("label", ""));
        String text = name.isEmpty() ? null : lang.get(name);
        if (text != null) {
            String t = clean(text);
            return t.isEmpty() || "-".equals(t) ? null : t;
        }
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
        if (label.isEmpty() && def != null && def.optJSONObject("option") != null) {
            label = def.optJSONObject("option").optString(val, "");   // 구형: option {"0":"@..."}
        }
        if (label.contains("NOT_SELECTED") || label.endsWith("_NO_W")) return null;
        String text = label.isEmpty() ? null : lang.get(label);
        if (text != null) {
            String t = clean(text);
            return t.isEmpty() || "-".equals(t) ? null : t;
        }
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

    /**
     * 모델 정의와 언어팩(합쳐 1MB 이상)을 처음 한 번만 받아, 화면에 쓰는 항목과 이름만 남긴
     * 작은 캐시(수 KB)로 저장한다. 다음부터는 이 캐시만 읽어서 메모리를 거의 쓰지 않는다.
     * @return {모델(필요한 부분만), 이름표(라벨→한글)}
     */
    private JSONObject[] compactModel(JSONObject dev, JSONObject dash) throws Exception {
        String mUrl = dev.optString("modelJsonUri", dev.optString("modelJsonUrl", ""));
        String[] langUrls = {
                dash == null ? "" : dash.optString("langPackCommonUri", ""),
                dev.optString("langPackProductTypeUri", dev.optString("langPackProductTypeUrl", "")),
                dev.optString("langPackModelUri", dev.optString("langPackModelUrl", ""))};
        // 주소의 서명 값은 바뀔 수 있으니 '?' 앞까지만으로 캐시 이름을 만든다
        StringBuilder key = new StringBuilder(noQuery(mUrl));
        for (String u : langUrls) key.append('|').append(noQuery(u));
        File f = new File(ctx.getFilesDir(), "v2c_" + sha256(key.toString()).substring(0, 24) + ".json");
        if (f.exists()) {
            try {
                JSONObject c = new JSONObject(readAll(new FileInputStream(f)));
                return new JSONObject[]{c.getJSONObject("m"), c.getJSONObject("l")};
            } catch (Exception ignored) { }
        }
        JSONObject full = fetchJson(mUrl);
        if (full.optJSONObject("dryer") != null && full.optJSONObject("dryer").has("MonitoringValue")) {
            full = full.getJSONObject("dryer");
        }
        // 1) 필요한 부분만 남긴 모델
        JSONObject m = new JSONObject();
        String valKey = full.has("MonitoringValue") ? "MonitoringValue" : "Value";
        JSONObject vals = full.optJSONObject(valKey);
        for (String k : new String[]{"Monitoring", "Config", valKey}) if (full.has(k)) m.put(k, full.get(k));
        java.util.Set<String> labels = new java.util.HashSet<>();
        if (vals != null) {
            Iterator<String> it = vals.keys();
            while (it.hasNext()) {
                JSONObject def = vals.optJSONObject(it.next());
                if (def == null) continue;
                String ref = def.optString("ref", "");
                JSONArray optArr = def.optJSONArray("option");
                if (ref.isEmpty() && optArr != null && "reference".equalsIgnoreCase(def.optString("type"))) ref = optArr.optString(0, "");
                if (!ref.isEmpty() && full.optJSONObject(ref) != null && !m.has(ref)) {
                    JSONObject table = full.getJSONObject(ref), slim = new JSONObject();
                    Iterator<String> ti = table.keys();
                    while (ti.hasNext()) {
                        String id = ti.next();
                        JSONObject e = table.optJSONObject(id);
                        if (e == null) continue;
                        JSONObject se = new JSONObject();
                        for (String fk : new String[]{"name", "label", "_comment"}) if (e.has(fk)) se.put(fk, e.opt(fk));
                        slim.put(id, se);
                        labels.add(e.optString("name", e.optString("label", "")));
                    }
                    m.put(ref, slim);
                }
                collectLabels(def.opt("option"), labels);
                JSONObject vm = def.optJSONObject("valueMapping");
                if (vm != null) {
                    Iterator<String> vi = vm.keys();
                    while (vi.hasNext()) {
                        JSONObject e = vm.optJSONObject(vi.next());
                        if (e != null) labels.add(e.optString("label", ""));
                    }
                }
            }
        }
        full = null;   // 큰 원본은 바로 버린다
        // 2) 언어팩에서 쓰는 이름만 (뒤 언어팩이 앞 것을 덮어씀: 공통 → 제품 → 모델)
        JSONObject l = new JSONObject();
        for (String u : langUrls) {
            JSONObject pack = fetchJson(u).optJSONObject("pack");
            if (pack == null) continue;
            for (String lb : labels) if (!lb.isEmpty() && pack.has(lb)) l.put(lb, pack.optString(lb));
        }
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(new JSONObject().put("m", m).put("l", l).toString().getBytes(StandardCharsets.UTF_8));
        }
        // 이전 버전이 남긴 큰 원본 캐시 정리
        File[] old = ctx.getFilesDir().listFiles();
        if (old != null) for (File o : old) if (o.getName().startsWith("v2_")) //noinspection ResultOfMethodCallIgnored
            o.delete();
        log("모델·언어팩 요약 캐시 생성: 이름 " + l.length() + "개, " + f.length() + "바이트");
        return new JSONObject[]{m, l};
    }

    /** 옵션 값에서 '@…' 라벨과 비트 옵션 이름을 모은다 */
    private static void collectLabels(Object opt, java.util.Set<String> out) {
        if (opt instanceof JSONObject) {
            JSONObject o = (JSONObject) opt;
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                Object v = o.opt(it.next());
                if (v instanceof String) out.add((String) v);
            }
        } else if (opt instanceof JSONArray) {
            JSONArray a = (JSONArray) opt;
            for (int i = 0; i < a.length(); i++) {
                JSONObject b = a.optJSONObject(i);
                if (b != null) out.add(b.optString("value", ""));
            }
        }
    }

    private static String noQuery(String u) {
        int q = u == null ? -1 : u.indexOf('?');
        return u == null ? "" : q > 0 ? u.substring(0, q) : u;
    }

    private static JSONObject fetchJson(String url) {
        if (url == null || url.isEmpty()) return new JSONObject();
        try {
            String s = http("model", "GET", url, null, null);
            if (s.startsWith("\uFEFF")) s = s.substring(1);
            return new JSONObject(s);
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
            String lu = "model".equals(step) && url.indexOf('?') > 0 ? url.substring(0, url.indexOf('?')) + "?…" : url;
            log(step + " " + method + " " + lu + " → 실패: " + e.getClass().getSimpleName() + " " + e.getMessage()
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
                int q = url.indexOf('?');
                log(step + " " + method + " " + (q > 0 ? url.substring(0, q) + "?…" : url) + " → " + code + " (" + s.length() + "자)");
            } else if ("dashboard".equals(step)) {
                log(step + " " + method + " " + url + " → " + code + " " + summarizeDashboard(s));
            } else if ("gateway".equals(step)) {
                String rc = "";
                try { rc = new JSONObject(s).optString("resultCode"); } catch (Exception ignored) { }
                log(step + " " + method + " " + url + " → " + code + " resultCode=" + rc);
            } else {
                log(step + " " + method + " " + url + " → " + code + " " + safe(s, 400));
            }
            if (code >= 400) {
                // 오류 본문이 JSON이면 호출한 쪽이 해석하도록 그대로 돌려준다
                if (s.trim().startsWith("{") && (s.contains("\"error\"") || s.contains("resultCode"))) return s;
                throw new HttpError(code, safe(s, 120));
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

    /** 페이지 주소를 값 없이 기록: scheme://host/path ?[항목 이름] */
    static void nav(String what, String url) {
        if (url == null) { log(what + " (주소 없음)"); return; }
        String u = url;
        String keys = "";
        int q = u.indexOf('?');
        if (q >= 0) {
            keys = " ?" + query(u).keySet();
            u = u.substring(0, q);
        }
        int h = u.indexOf('#');
        if (h >= 0) u = u.substring(0, h);
        if (u.length() > 120) u = u.substring(0, 120) + "…";
        log(what + " " + u + keys);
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

    private static final java.util.Set<String> ALLOW = new java.util.HashSet<>(java.util.Arrays.asList(
            "resultCode", "returnCd", "code", "message", "status", "error", "errorCode", "error_description",
            "userIDType", "countryCode", "languageCode", "platformType", "deviceType", "expires_in", "returnMsg"));

    /** 응답에서 값은 모두 빼고, 허용한 항목(오류 코드 등)의 값만 남긴다 */
    static String safe(String body, int max) {
        String t = body == null ? "" : body.trim();
        String out;
        try {
            if (t.startsWith("{")) out = safeObj(new JSONObject(t), 0);
            else if (t.startsWith("[")) out = "[목록 " + new JSONArray(t).length() + "개]";
            else if (t.isEmpty()) out = "(빈 응답)";
            else {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("<title>([^<]{0,80})</title>").matcher(t);
                out = "(JSON 아님, " + t.length() + "자" + (m.find() ? ", 제목: " + m.group(1).trim() : "") + ")";
            }
        } catch (Exception e) {
            out = "(해석 불가, " + t.length() + "자)";
        }
        if (max > 0 && out.length() > max) out = out.substring(0, max) + "…";
        return out;
    }

    private static String safeObj(JSONObject o, int depth) {
        StringBuilder sb = new StringBuilder("{");
        Iterator<String> it = o.keys();
        boolean first = true;
        while (it.hasNext()) {
            String k = it.next();
            if (!first) sb.append(", ");
            first = false;
            sb.append(k);
            Object v = o.opt(k);
            if (v instanceof JSONObject) {
                sb.append(depth < 2 ? "=" + safeObj((JSONObject) v, depth + 1) : "={…}");
            } else if (v instanceof JSONArray) {
                sb.append("=[").append(((JSONArray) v).length()).append("개]");
            } else if (ALLOW.contains(k)) {
                String sv = String.valueOf(v);
                sb.append('=').append(sv.length() > 80 ? sv.substring(0, 80) + "…" : sv);
            }
        }
        return sb.append('}').toString();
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
