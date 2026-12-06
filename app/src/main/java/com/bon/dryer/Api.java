package com.bon.dryer;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * LG ThinQ Connect 공식 API (PAT 방식) 최소 구현.
 * 문서: https://thinq.developer.lge.com/ko/cloud/docs/thinq-connect
 */
final class Api {
    /** LG가 공개 SDK(pythinqconnect)에 넣어 둔 ThinQ Connect 공용 API 키 */
    private static final String API_KEY = "v6GFvkweNo7DK7yD3ylIZ9w52aKBU0eJ7wLXkSR3";

    static final class ApiException extends Exception {
        final String code;
        ApiException(String code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private final String token, country, clientId;

    Api(Context c) {
        Prefs p = new Prefs(c);
        this.token = p.token();
        this.country = p.country();
        this.clientId = p.clientId();
    }

    Api(String token, String country, String clientId) {
        this.token = token;
        this.country = country;
        this.clientId = clientId;
    }

    static String region(String country) {
        switch (country) {
            // 미주
            case "US": case "CA": case "MX": case "BR": case "AR": case "CL": case "CO": case "PE":
                return "aic";
            // 유럽·중동·아프리카
            case "GB": case "DE": case "FR": case "IT": case "ES": case "NL": case "PL": case "SE":
            case "PT": case "AT": case "BE": case "CH": case "CZ": case "DK": case "FI": case "NO":
            case "IE": case "GR": case "HU": case "RO": case "TR": case "RU": case "UA": case "IL":
            case "AE": case "SA": case "EG": case "ZA": case "IN":
                return "eic";
            // 한국·아시아·오세아니아
            default:
                return "kic";
        }
    }

    JSONArray devices() throws IOException, ApiException {
        Object r = request("GET", "devices", null);
        return r instanceof JSONArray ? (JSONArray) r : new JSONArray();
    }

    Object state(String deviceId) throws IOException, ApiException {
        return request("GET", "devices/" + deviceId + "/state", null);
    }

    JSONObject profile(String deviceId) throws IOException, ApiException {
        Object r = request("GET", "devices/" + deviceId + "/profile", null);
        return r instanceof JSONObject ? (JSONObject) r : new JSONObject();
    }

    Object control(String deviceId, JSONObject payload) throws IOException, ApiException {
        return request("POST", "devices/" + deviceId + "/control", payload);
    }

    /** 공식 API 에너지 프로필: 지원하는 사용 기록 항목 목록 */
    JSONObject energyProfile(String deviceId) throws IOException, ApiException {
        Object r = request("GET", "devices/energy/" + deviceId + "/profile", null);
        V2.log("공식 에너지 프로필 → " + V2.safeAll(r == null ? "" : r.toString()));
        return r instanceof JSONObject ? (JSONObject) r : new JSONObject();
    }

    /** 공식 API 사용 기록. period = MONTHLY(yyyyMM) 또는 DAILY(yyyyMMdd) */
    JSONArray energyUsage(String deviceId, String property, String period, String start, String end)
            throws IOException, ApiException {
        Object r = request("GET", "devices/energy/" + deviceId + "/usage?property=" + property
                + "&period=" + period + "&startDate=" + start + "&endDate=" + end, null);
        JSONObject o = r instanceof JSONObject ? (JSONObject) r : null;
        JSONObject res = o == null ? null : o.optJSONObject("result");
        JSONArray list = res == null ? null : res.optJSONArray("dataList");
        V2.log("공식 사용 기록 " + property + " " + period + " " + start + "~" + end + " → "
                + (list == null ? "dataList 없음 " + V2.safeAll(r == null ? "" : r.toString()) : list.length() + "개, 예: "
                + (list.length() > 0 ? list.optJSONObject(0) : "")));
        return list == null ? new JSONArray() : list;
    }

    private static String messageId() {
        UUID u = UUID.randomUUID();
        ByteBuffer b = ByteBuffer.allocate(16);
        b.putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits());
        String s = Base64.encodeToString(b.array(), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        return s.length() > 22 ? s.substring(0, 22) : s;
    }

    private Object request(String method, String path, JSONObject body) throws IOException, ApiException {
        URL url = new URL("https://api-" + region(country) + ".lgthinq.com/" + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("x-country", country);
            c.setRequestProperty("x-message-id", messageId());
            c.setRequestProperty("x-client-id", clientId);
            c.setRequestProperty("x-api-key", API_KEY);
            c.setRequestProperty("x-service-phase", "OP");
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setRequestProperty("x-conditional-control", "true");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(data);
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : read(in);
            JSONObject json;
            try {
                json = new JSONObject(text);
            } catch (Exception e) {
                if (code >= 400) throw new ApiException(String.valueOf(code), "서버 응답 오류 (HTTP " + code + ")");
                return null;
            }
            if (code >= 400) {
                JSONObject err = json.optJSONObject("error");
                String ec = err != null ? err.optString("code", String.valueOf(code)) : String.valueOf(code);
                String em = err != null ? err.optString("message", "") : "";
                if (path.startsWith("devices/energy")) V2.log("공식 API 오류 " + path.replaceAll("devices/energy/[^/]+/", "devices/energy/＊/") + " → HTTP " + code + " 코드 " + ec + " " + em);
                throw new ApiException(ec, em);
            }
            return json.opt("response");
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        }
    }

    /** 사람이 이해할 수 있는 오류 문장 */
    static String friendly(Throwable t) {
        if (t instanceof ApiException) {
            ApiException e = (ApiException) t;
            switch (e.code) {
                case "1103": case "1218": case "1302": case "401":
                    return "토큰이 올바르지 않거나 만료됐어요. 설정에서 토큰을 다시 넣어 주세요.";
                case "1303": case "1202":
                    return "LG 계정을 찾지 못했어요. 국가 설정이 계정 국가와 같은지 확인해 주세요.";
                case "1304":
                    return "ThinQ 앱에서 약관 동의가 필요해요. ThinQ 앱에 한 번 로그인해 주세요.";
                case "1305": case "1309": case "1308":
                    return "토큰에 이 기능 권한이 없어요. 토큰을 만들 때 기기 제어·상태 조회 권한을 모두 체크해 주세요.";
                case "1306":
                    return "요청이 너무 많아요. 잠시 후 다시 시도해 주세요.";
                case "1307":
                    return "이 국가는 지원하지 않아요. 국가 설정을 확인해 주세요.";
                case "1205": case "1213": case "1212": case "1211": case "1224":
                    return "건조기를 찾지 못했어요. 설정에서 기기를 다시 선택해 주세요.";
                case "1222":
                    return "건조기가 인터넷에 연결돼 있지 않아요. 건조기 전원과 와이파이를 확인해 주세요.";
                case "2301":
                    return "건조기에서 '원격 제어'가 꺼져 있어요. 건조기의 원격 제어 버튼을 눌러 켠 뒤 다시 시도해 주세요.";
                case "2302": case "2205": case "1223":
                    return "지금 건조기 상태에서는 할 수 없는 동작이에요.";
                case "2303":
                    return "건조기에 오류가 있어서 실행할 수 없어요. 건조기 화면을 확인해 주세요.";
                case "2304":
                    return "건조기 전원이 꺼져 있어요. 건조기 전원을 먼저 켜 주세요.";
                case "2305":
                    return "지금 선택된 모드에서는 할 수 없는 동작이에요.";
                case "1220": case "2201": case "1219": case "2101": case "1221": case "2202":
                    return "이 건조기는 지원하지 않는 기능이에요.";
                case "2208": case "2209": case "2210": case "2214": case "2212":
                    return "건조기가 응답하지 않아요. 잠시 후 다시 시도해 주세요.";
                case "2207": case "1102": case "1311":
                    return "건조기가 이 명령을 받아들이지 않았어요.";
                case "2000": case "0000":
                    return "LG 서버에 문제가 생겼어요. 잠시 후 다시 시도해 주세요.";
                default:
                    String m = e.getMessage();
                    return "요청에 실패했어요 (코드 " + e.code + (m == null || m.isEmpty() ? "" : ", " + m) + ")";
            }
        }
        if (t instanceof java.net.UnknownHostException || t instanceof java.net.SocketTimeoutException
                || t instanceof java.net.ConnectException) {
            return "인터넷 연결을 확인해 주세요.";
        }
        return "문제가 생겼어요: " + t.getClass().getSimpleName()
                + (t.getMessage() == null ? "" : " (" + t.getMessage() + ")");
    }
}
