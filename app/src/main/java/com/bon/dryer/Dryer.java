package com.bon.dryer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 건조기 상태/프로필 해석. 일반 건조기, 워시타워 건조기, 워시타워 일체형(dryer 하위 객체)을 모두 다룬다. */
final class Dryer {

    static boolean isDryerType(String type) {
        return "DEVICE_DRYER".equals(type) || "DEVICE_WASHTOWER_DRYER".equals(type)
                || "DEVICE_WASHTOWER".equals(type);
    }

    /** 워시타워 일체형은 상태·제어가 "dryer" 하위 객체에 들어간다 */
    static boolean nested(String type) {
        return "DEVICE_WASHTOWER".equals(type);
    }

    static JSONObject wrap(String type, JSONObject payload) {
        if (!nested(type)) return payload;
        JSONObject o = new JSONObject();
        try { o.put("dryer", payload); } catch (Exception ignored) { }
        return o;
    }

    // ---------------------------------------------------------------- 상태

    static final class Status {
        String state = "";          // runState.currentState
        String error = "";          // error 값
        Boolean remote;             // 원격 제어 허용 여부 (모르면 null)
        int remainMin = -1;         // 남은 시간(분)
        int totalMin = -1;          // 전체 시간(분)
        int startDelayMin = -1;     // 예약 시작까지(분)
        int stopDelayMin = -1;      // 예약 종료까지(분)
    }

    static Status parse(Object raw, String type) {
        Status s = new Status();
        JSONObject o = null;
        if (raw instanceof JSONArray) {
            JSONArray a = (JSONArray) raw;
            for (int i = 0; i < a.length(); i++) {
                JSONObject it = a.optJSONObject(i);
                if (it == null) continue;
                if (o == null) o = it;
                JSONObject loc = it.optJSONObject("location");
                if (loc != null && "DRYER".equalsIgnoreCase(loc.optString("locationName"))) { o = it; break; }
            }
        } else if (raw instanceof JSONObject) {
            o = (JSONObject) raw;
        }
        if (o == null) return s;
        JSONObject top = o;
        if (o.optJSONObject("dryer") != null) o = o.optJSONObject("dryer");

        JSONObject run = o.optJSONObject("runState");
        if (run != null) s.state = run.optString("currentState", "");

        Object err = o.opt("error");
        if (err == null) err = top.opt("error");
        if (err instanceof String) s.error = (String) err;
        else if (err instanceof JSONObject) s.error = ((JSONObject) err).optString("error", "");

        JSONObject rc = o.optJSONObject("remoteControlEnable");
        if (rc == null) rc = top.optJSONObject("remoteControlEnable");
        if (rc != null && rc.has("remoteControlEnabled")) s.remote = rc.optBoolean("remoteControlEnabled");

        JSONObject t = o.optJSONObject("timer");
        if (t != null) {
            s.remainMin = minutes(t, "remainHour", "remainMinute");
            s.totalMin = minutes(t, "totalHour", "totalMinute");
            s.startDelayMin = minutes(t, "relativeHourToStart", "relativeMinuteToStart");
            s.stopDelayMin = minutes(t, "relativeHourToStop", "relativeMinuteToStop");
        }
        return s;
    }

    private static int minutes(JSONObject t, String h, String m) {
        if (!t.has(h) && !t.has(m)) return -1;
        return t.optInt(h, 0) * 60 + t.optInt(m, 0);
    }

    static boolean active(String st) {
        switch (st) {
            case "RUNNING": case "DETECTING": case "COOLING": case "DRYING":
            case "STEAM_SOFTENING": case "REFRESHING":
                return true;
            default:
                return false;
        }
    }

    static boolean done(String st) {
        return "END".equals(st) || "WRINKLE_CARE".equals(st) || "COOL_DOWN".equals(st);
    }

    static String label(String st) {
        switch (st) {
            case "POWER_OFF": return "전원 꺼짐";
            case "INITIAL": return "대기 중";
            case "DETECTING": return "건조물 감지 중";
            case "PAUSE": return "일시정지";
            case "COOLING": return "냉각 중";
            case "RUNNING": case "DRYING": return "건조 중";
            case "STEAM_SOFTENING": return "스팀 중";
            case "REFRESHING": return "리프레시 중";
            case "WRINKLE_CARE": case "COOL_DOWN": return "구김 방지 중";
            case "END": return "건조 완료";
            case "RESERVED": return "예약됨";
            case "ERROR": return "오류";
            case "SLEEP": return "절전 대기";
            case "DIAGNOSIS": return "진단 중";
            case "FIRMWARE": return "업데이트 중";
            case "UNSUPPORTED": case "": return "알 수 없음";
            default: return st;
        }
    }

    static String errorLabel(String e) {
        switch (e) {
            case "TEMPERATURE_SENSOR_ERROR": return "온도 센서 오류";
            case "COMPRESSOR_ERROR": return "압축기 오류";
            case "DRAINMOTOR_ERROR": return "배수 모터 오류";
            case "EMPTY_WATER_ALERT_ERROR": return "물통을 비워 주세요";
            case "HIGH_TEMPERATURE_DETECTION_ERROR": return "고온 감지 오류";
            case "MOTOR_LOCK_ERROR": return "모터 잠김 오류";
            case "DOOR_SENSOR_ERROR": return "문 센서 오류";
            case "DOOR_OPEN_ERROR": return "문이 열려 있어요";
            case "DOOR_LOCK_ERROR": return "문 잠김 오류";
            case "NO_FILTER_ERROR": return "필터가 없어요";
            case "FILTER_CLOGGING_ERROR": return "필터가 막혔어요. 필터를 청소해 주세요";
            case "HIGH_POWER_SUPPLY_ERROR": return "전원 전압 오류";
            case "POWER_CODE_CONNECTION_ERROR": return "전원 코드 연결 오류";
            case "FAN_MOTOR_ERROR": return "팬 모터 오류";
            default: return e;
        }
    }

    static String hm(int min) {
        if (min < 0) return "-";
        int h = min / 60, m = min % 60;
        if (h == 0) return m + "분";
        if (m == 0) return h + "시간";
        return h + "시간 " + m + "분";
    }

    // ---------------------------------------------------------------- 프로필

    static final class Profile {
        List<String> modes = new ArrayList<>();   // dryerOperationMode 쓰기 가능 값
        boolean startDelay, stopDelay;
        int startMin = 1, startMax = 19, stopMin = 1, stopMax = 19;
    }

    static Profile parseProfile(String json) {
        Profile p = new Profile();
        if (json == null || json.isEmpty()) {
            // 프로필을 못 받았을 때 기본값
            p.modes.add("START"); p.modes.add("STOP"); p.modes.add("POWER_OFF");
            return p;
        }
        try {
            JSONObject root = new JSONObject(json);
            if (root.optJSONObject("dryer") != null) root = root.optJSONObject("dryer");
            Object propRaw = root.opt("property");
            JSONObject prop = null;
            if (propRaw instanceof JSONObject) prop = (JSONObject) propRaw;
            else if (propRaw instanceof JSONArray) prop = ((JSONArray) propRaw).optJSONObject(0);
            if (prop == null) prop = root;

            JSONObject op = prop.optJSONObject("operation");
            JSONObject mode = op == null ? null : op.optJSONObject("dryerOperationMode");
            if (mode != null) {
                JSONObject v = mode.optJSONObject("value");
                JSONArray w = v == null ? null : v.optJSONArray("w");
                if (w != null) for (int i = 0; i < w.length(); i++) p.modes.add(w.optString(i));
            }

            JSONObject timer = prop.optJSONObject("timer");
            if (timer != null) {
                int[] r = range(timer.optJSONObject("relativeHourToStart"));
                if (r != null) { p.startDelay = true; p.startMin = r[0]; p.startMax = r[1]; }
                r = range(timer.optJSONObject("relativeHourToStop"));
                if (r != null) { p.stopDelay = true; p.stopMin = r[0]; p.stopMax = r[1]; }
            }
        } catch (Exception ignored) { }
        return p;
    }

    /** 쓰기 가능한 range 속성이면 {min,max}, 아니면 null */
    private static int[] range(JSONObject a) {
        if (a == null) return null;
        JSONArray modeArr = a.optJSONArray("mode");
        boolean writable = false;
        if (modeArr != null) for (int i = 0; i < modeArr.length(); i++) if ("w".equals(modeArr.optString(i))) writable = true;
        if (!writable) return null;
        JSONObject v = a.optJSONObject("value");
        JSONObject w = v == null ? null : v.optJSONObject("w");
        if (w == null) w = v;
        int min = 1, max = 19;
        if (w != null) {
            min = Math.max(1, w.optInt("min", 1));
            max = w.optInt("max", 19);
            if (max < min) max = min;
        }
        return new int[]{min, max};
    }
}
