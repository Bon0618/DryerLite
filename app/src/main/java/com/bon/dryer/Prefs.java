package com.bon.dryer;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/** 앱 설정 저장소. 토큰은 앱 전용 공간(SharedPreferences)에만 저장된다. */
final class Prefs {
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("dryer", Context.MODE_PRIVATE);
    }

    String token() { return sp.getString("token", ""); }
    void token(String v) { sp.edit().putString("token", v).apply(); }

    String country() { return sp.getString("country", "KR"); }
    void country(String v) { sp.edit().putString("country", v).apply(); }

    /** ThinQ Connect 요청에 필요한 클라이언트 ID. 설치마다 한 번 만들고 계속 쓴다. */
    String clientId() {
        String id = sp.getString("clientId", "");
        if (id.isEmpty()) {
            id = "dryerlite-" + UUID.randomUUID();
            sp.edit().putString("clientId", id).apply();
        }
        return id;
    }

    String deviceId() { return sp.getString("deviceId", ""); }
    String deviceName() { return sp.getString("deviceName", "건조기"); }
    String deviceType() { return sp.getString("deviceType", ""); }
    void device(String id, String name, String type) {
        sp.edit().putString("deviceId", id).putString("deviceName", name)
                .putString("deviceType", type).remove("profile").remove("lastState").apply();
    }

    String profile() { return sp.getString("profile", ""); }
    void profile(String v) { sp.edit().putString("profile", v).apply(); }

    boolean notifyOn() { return sp.getBoolean("notify", true); }
    void notifyOn(boolean v) { sp.edit().putBoolean("notify", v).apply(); }

    String lastState() { return sp.getString("lastState", ""); }
    void lastState(String v) { sp.edit().putString("lastState", v).apply(); }

    String lastStatusJson() { return sp.getString("lastStatus", ""); }
    void lastStatusJson(String v) { sp.edit().putString("lastStatus", v).putLong("lastStatusAt", System.currentTimeMillis()).apply(); }
    long lastStatusAt() { return sp.getLong("lastStatusAt", 0); }

    void clearAll() {
        String cid = clientId();
        sp.edit().clear().putString("clientId", cid).apply();
    }
}
