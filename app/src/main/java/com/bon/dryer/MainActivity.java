package com.bon.dryer;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final long AUTO_REFRESH_MS = 15_000;
    private static final String PAT_URL = "https://connect-pat.lgthinq.com";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Prefs prefs;
    private boolean night, resumed, busy;

    // 색
    private int cBg, cCard, cText, cSub, cPrimary, cOnPrimary, cDanger, cTrack, cOk;

    // 메인 화면 뷰
    private FrameLayout root;
    private TextView tState, tRemain, tInfo, tError, tUpdated, tMsg, tRemoteHint;
    private ProgressBar progress;
    private final List<View> commandButtons = new ArrayList<>();
    private Dryer.Profile profile;
    private Dryer.Status lastStatus;
    private V2 v2;
    private int usageYear;
    private BarChart chart;
    private TextView uYear, uTotal, uSel, uNote;
    private double[] usageVals;
    private String usageUnit = "회";
    private boolean usageBusy;
    private LinearLayout v2Box;
    private TextView v2Note;
    private View v2Btn;
    private boolean v2Busy;

    private final Runnable autoRefresh = new Runnable() {
        @Override public void run() {
            if (resumed && hasDevice()) refresh(false);
            ui.postDelayed(this, AUTO_REFRESH_MS);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        v2 = new V2(this);
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        cBg = night ? 0xFF111214 : 0xFFF4F5F8;
        cCard = night ? 0xFF1E2024 : 0xFFFFFFFF;
        cText = night ? 0xFFECEDEF : 0xFF17181A;
        cSub = night ? 0xFF9A9DA3 : 0xFF6B6F76;
        cPrimary = night ? 0xFF8C9EFF : 0xFF3D5AFE;
        cOnPrimary = night ? 0xFF0B1033 : 0xFFFFFFFF;
        cDanger = night ? 0xFFFF8A80 : 0xFFD32F2F;
        cTrack = night ? 0xFF2C2F35 : 0xFFE3E5EA;
        cOk = night ? 0xFF81C995 : 0xFF2E7D32;
        root = new FrameLayout(this);
        root.setBackgroundColor(cBg);
        setContentView(root);
        show();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        ui.removeCallbacks(autoRefresh);
        if (hasDevice()) { refresh(false); ui.postDelayed(autoRefresh, AUTO_REFRESH_MS); }
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(autoRefresh);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    private boolean hasDevice() {
        return !prefs.token().isEmpty() && !prefs.deviceId().isEmpty();
    }

    private void show() {
        root.removeAllViews();
        commandButtons.clear();
        if (prefs.token().isEmpty()) showSetup();
        else if (prefs.deviceId().isEmpty()) pickDevice();
        else showMain();
    }

    // ================================================================ 설정 화면

    private void showSetup() {
        LinearLayout col = page();
        col.addView(title("건조기 연결"));
        col.addView(sub("LG 공식 ThinQ Connect API로 건조기만 가볍게 제어해요. 처음 한 번만 토큰을 넣으면 돼요."), lp(0, 4, 0, 16));

        LinearLayout card = card();
        card.addView(body("1. 아래 버튼으로 토큰 페이지를 열고 LG 계정(이메일)으로 로그인\n"
                + "2. ADD NEW TOKEN → 이름 입력 → 권한을 모두 체크 → CREATE TOKEN\n"
                + "3. 만들어진 토큰을 복사해 아래 칸에 붙여넣기"));
        View open = button("토큰 발급 페이지 열기", false, v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PAT_URL))); }
            catch (Exception e) { toast("브라우저를 열 수 없어요"); }
        });
        card.addView(open, lp(0, 14, 0, 0));
        col.addView(card);

        LinearLayout card2 = card();
        card2.addView(label("토큰"));
        EditText token = input("여기에 토큰 붙여넣기", false);
        token.setText(prefs.token());
        card2.addView(token, lp(0, 6, 0, 0));
        View paste = button("붙여넣기", false, v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            ClipData cd = cm == null ? null : cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                token.setText(cd.getItemAt(0).getText().toString().trim());
            } else toast("클립보드가 비어 있어요");
        });
        card2.addView(paste, lp(0, 8, 0, 0));
        card2.addView(label("국가 코드 (한국은 KR)"), lp(0, 16, 0, 0));
        EditText country = input("KR", true);
        country.setText(prefs.country());
        card2.addView(country, lp(0, 6, 0, 0));
        col.addView(card2, lp(0, 12, 0, 0));

        TextView msg = sub("");
        msg.setTextColor(cDanger);
        col.addView(msg, lp(0, 12, 0, 0));

        View connect = button("연결하기", true, null);
        connect.setOnClickListener(v -> {
            String t = token.getText().toString().replaceAll("\\s", "");
            String cc = country.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (cc.isEmpty()) cc = "KR";
            if (t.isEmpty()) { msg.setText("토큰을 넣어 주세요."); return; }
            final String fcc = cc;
            msg.setTextColor(cSub);
            msg.setText("연결하는 중…");
            connect.setEnabled(false);
            io.execute(() -> {
                try {
                    JSONArray list = new Api(t, fcc, prefs.clientId()).devices();
                    ui.post(() -> {
                        prefs.token(t);
                        prefs.country(fcc);
                        connect.setEnabled(true);
                        chooseFrom(list, msg);
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        connect.setEnabled(true);
                        msg.setTextColor(cDanger);
                        msg.setText(Api.friendly(e));
                    });
                }
            });
        });
        col.addView(connect, lp(0, 8, 0, 0));
        root.addView(scroll(col));
    }

    /** 저장된 토큰으로 기기 목록을 다시 받아 선택 */
    private void pickDevice() {
        LinearLayout col = page();
        col.addView(title("건조기 선택"));
        TextView msg = sub("기기 목록을 불러오는 중…");
        col.addView(msg, lp(0, 8, 0, 0));
        View back = button("토큰 다시 입력", false, v -> { prefs.clearAll(); show(); });
        col.addView(back, lp(0, 16, 0, 0));
        root.addView(scroll(col));
        io.execute(() -> {
            try {
                JSONArray list = new Api(this).devices();
                ui.post(() -> chooseFrom(list, msg));
            } catch (Exception e) {
                ui.post(() -> { msg.setTextColor(cDanger); msg.setText(Api.friendly(e)); });
            }
        });
    }

    private void chooseFrom(JSONArray list, TextView msg) {
        List<String[]> dryers = new ArrayList<>();   // id, name, type, model
        StringBuilder others = new StringBuilder();
        for (int i = 0; i < list.length(); i++) {
            JSONObject d = list.optJSONObject(i);
            if (d == null) continue;
            JSONObject info = d.optJSONObject("deviceInfo");
            if (info == null) info = new JSONObject();
            String type = info.optString("deviceType");
            String alias = info.optString("alias", info.optString("modelName", "건조기"));
            if (Dryer.isDryerType(type)) {
                dryers.add(new String[]{d.optString("deviceId"), alias, type, info.optString("modelName")});
            } else {
                if (others.length() > 0) others.append(", ");
                others.append(alias);
            }
        }
        if (dryers.isEmpty()) {
            msg.setTextColor(cDanger);
            msg.setText("계정에서 건조기를 찾지 못했어요."
                    + (others.length() > 0 ? "\n등록된 기기: " + others : "\n등록된 기기가 없어요. ThinQ 앱에 건조기가 등록돼 있는지 확인해 주세요."));
            return;
        }
        if (dryers.size() == 1) { select(dryers.get(0)); return; }
        String[] names = new String[dryers.size()];
        for (int i = 0; i < names.length; i++) {
            String[] d = dryers.get(i);
            names[i] = d[1] + (d[3].isEmpty() ? "" : "  (" + d[3] + ")");
        }
        new AlertDialog.Builder(this)
                .setTitle("어느 건조기를 쓸까요?")
                .setItems(names, (dlg, which) -> select(dryers.get(which)))
                .setCancelable(false)
                .show();
    }

    private void select(String[] d) {
        prefs.device(d[0], d[1], d[2]);
        show();
    }

    private void loadProfile() {
        io.execute(() -> {
            try {
                JSONObject pr = new Api(this).profile(prefs.deviceId());
                prefs.profile(pr.toString());
                ui.post(() -> { if (!isFinishing()) show(); });
            } catch (Exception ignored) { }
        });
    }

    // ================================================================ 메인 화면

    private void showMain() {
        profile = Dryer.parseProfile(prefs.profile());
        LinearLayout col = page();

        // 머리글
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = title(prefs.deviceName());
        head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView gear = new TextView(this);
        gear.setText("설정");
        gear.setTextColor(cPrimary);
        gear.setTextSize(15);
        gear.setPadding(dp(12), dp(8), dp(4), dp(8));
        gear.setOnClickListener(v -> settingsMenu());
        head.addView(gear);
        col.addView(head);

        // 상태 카드
        LinearLayout st = card();
        tState = new TextView(this);
        tState.setTextColor(cText);
        tState.setTextSize(30);
        tState.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        st.addView(tState);
        tRemain = new TextView(this);
        tRemain.setTextColor(cPrimary);
        tRemain.setTextSize(20);
        st.addView(tRemain, lp(0, 2, 0, 0));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(cPrimary));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(cTrack));
        st.addView(progress, lp(0, 12, 0, 4));
        tError = sub("");
        tError.setTextColor(cDanger);
        tError.setTextSize(15);
        st.addView(tError, lp(0, 4, 0, 0));
        tInfo = sub("");
        st.addView(tInfo, lp(0, 4, 0, 0));
        tUpdated = sub("");
        tUpdated.setTextSize(12);
        st.addView(tUpdated, lp(0, 8, 0, 0));
        col.addView(st, lp(0, 12, 0, 0));

        // 추가 정보 카드 (비공식)
        col.addView(buildV2Card(), lp(0, 12, 0, 0));

        // 사용 기록 카드 (공식 API)
        col.addView(buildUsageCard(), lp(0, 12, 0, 0));

        // 조작 카드
        LinearLayout ctl = card();
        ctl.addView(label("조작"));
        LinearLayout row = new LinearLayout(this);
        boolean any = false;
        if (profile.modes.isEmpty() || profile.modes.contains("START")) {
            row.addView(cmd("시작", true, "START"), weight(0, 4)); any = true;
        }
        if (profile.modes.isEmpty() || profile.modes.contains("STOP")) {
            row.addView(cmd("일시정지", false, "STOP"), weight(4, 0)); any = true;
        }
        if (any) ctl.addView(row, lp(0, 10, 0, 0));
        LinearLayout row2 = new LinearLayout(this);
        boolean any2 = false;
        if (profile.modes.isEmpty() || profile.modes.contains("POWER_OFF")) {
            row2.addView(cmd("전원 끄기", false, "POWER_OFF"), weight(0, profile.modes.contains("WAKE_UP") ? 4 : 0)); any2 = true;
        }
        if (profile.modes.contains("WAKE_UP")) {
            row2.addView(cmd("깨우기", false, "WAKE_UP"), weight(4, 0)); any2 = true;
        }
        if (any2) ctl.addView(row2, lp(0, 8, 0, 0));
        tRemoteHint = sub("코스는 건조기에서 고르고, 건조기의 '원격 제어'를 켠 다음 시작을 누르세요.");
        tRemoteHint.setTextSize(13);
        ctl.addView(tRemoteHint, lp(0, 10, 0, 0));
        tMsg = sub("");
        ctl.addView(tMsg, lp(0, 6, 0, 0));
        col.addView(ctl, lp(0, 12, 0, 0));

        // 예약 카드
        if (profile.startDelay || profile.stopDelay) {
            LinearLayout rs = card();
            rs.addView(label("예약"));
            LinearLayout r = new LinearLayout(this);
            if (profile.startDelay) {
                View b = button("몇 시간 후 시작", false, v -> pickHours(true));
                commandButtons.add(b);
                r.addView(b, weight(0, profile.stopDelay ? 4 : 0));
            }
            if (profile.stopDelay) {
                View b = button("몇 시간 후 종료", false, v -> pickHours(false));
                commandButtons.add(b);
                r.addView(b, weight(profile.startDelay ? 4 : 0, 0));
            }
            rs.addView(r, lp(0, 10, 0, 0));
            TextView h = sub("예약도 건조기의 원격 제어가 켜져 있어야 해요.");
            h.setTextSize(13);
            rs.addView(h, lp(0, 8, 0, 0));
            col.addView(rs, lp(0, 12, 0, 0));
        }

        // 알림 카드
        LinearLayout nc = card();
        LinearLayout nr = new LinearLayout(this);
        nr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout nt = new LinearLayout(this);
        nt.setOrientation(LinearLayout.VERTICAL);
        nt.addView(label("완료 알림"));
        TextView ns = sub("건조 중엔 남은 시간을, 끝나면 완료를 알려줘요. 앱을 닫아도 동작해요.");
        ns.setTextSize(13);
        nt.addView(ns, lp(0, 2, 0, 0));
        nr.addView(nt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        sw.setChecked(prefs.notifyOn());
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{cPrimary, night ? 0xFFBDBDBD : 0xFFFAFAFA}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{cPrimary & 0x80FFFFFF, cTrack}));
        sw.setOnCheckedChangeListener((v, on) -> {
            prefs.notifyOn(on);
            Checker.schedulePeriodic(this);
            if (on) { askNotifyPermission(); refresh(false); }
        });
        nr.addView(sw);
        nc.addView(nr);
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
            View bat = button("알림이 늦지 않게 배터리 최적화에서 빼기", false, v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                }
            });
            nc.addView(bat, lp(0, 12, 0, 0));
        }
        col.addView(nc, lp(0, 12, 0, 0));

        root.addView(scroll(col));

        // 마지막으로 받은 상태를 바로 보여주고(빠른 표시), 이어서 새로 받아온다
        String cached = prefs.lastStatusJson();
        if (!cached.isEmpty()) {
            try {
                Object raw = cached.trim().startsWith("[") ? new JSONArray(cached) : new JSONObject(cached);
                render(Dryer.parse(raw, prefs.deviceType()), prefs.lastStatusAt(), true);
            } catch (Exception ignored) { renderEmpty(); }
        } else renderEmpty();

        Checker.schedulePeriodic(this);
        if (prefs.notifyOn()) askNotifyPermission();
        if (prefs.profile().isEmpty()) loadProfile();
    }

    private void renderEmpty() {
        tState.setText("불러오는 중…");
        tRemain.setText("");
        progress.setVisibility(View.GONE);
        tInfo.setText("");
        tError.setVisibility(View.GONE);
        tUpdated.setText("");
    }

    private void render(Dryer.Status s, long at, boolean cached) {
        lastStatus = s;
        tState.setText(Dryer.label(s.state));
        boolean running = Dryer.active(s.state) || "PAUSE".equals(s.state);
        if (running && s.remainMin >= 0) {
            tRemain.setText(Dryer.hm(s.remainMin) + " 남음");
            tRemain.setVisibility(View.VISIBLE);
        } else if ("RESERVED".equals(s.state) && s.startDelayMin > 0) {
            tRemain.setText(Dryer.hm(s.startDelayMin) + " 후 시작");
            tRemain.setVisibility(View.VISIBLE);
        } else {
            tRemain.setVisibility(View.GONE);
        }
        if (running && s.totalMin > 0 && s.remainMin >= 0) {
            int done = Math.max(0, Math.min(1000, (int) ((s.totalMin - s.remainMin) * 1000L / s.totalMin)));
            progress.setProgress(done);
            progress.setVisibility(View.VISIBLE);
        } else progress.setVisibility(View.GONE);

        if (!s.error.isEmpty() && !"NO_ERROR".equals(s.error)) {
            tError.setText("⚠ " + Dryer.errorLabel(s.error));
            tError.setVisibility(View.VISIBLE);
        } else tError.setVisibility(View.GONE);

        StringBuilder info = new StringBuilder();
        if (s.remote != null) info.append("원격 제어: ").append(s.remote ? "켜짐" : "꺼짐");
        if (s.totalMin > 0 && running) {
            if (info.length() > 0) info.append("   ·   ");
            info.append("전체 ").append(Dryer.hm(s.totalMin));
        }
        if (s.stopDelayMin > 0) {
            if (info.length() > 0) info.append("\n");
            info.append("예약 종료까지 ").append(Dryer.hm(s.stopDelayMin));
        }
        tInfo.setText(info);
        tInfo.setTextColor(s.remote != null && !s.remote ? cSub : (s.remote != null ? cOk : cSub));
        tInfo.setVisibility(info.length() > 0 ? View.VISIBLE : View.GONE);

        String time = at > 0 ? new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(at)) : "";
        tUpdated.setText(cached ? (time.isEmpty() ? "" : time + " 기준 (새로 받는 중…)") : time + " 업데이트");
        if (tRemoteHint != null) tRemoteHint.setTextColor(s.remote != null && !s.remote ? cDanger : cSub);
    }

    private void refresh(boolean manual) {
        if (!hasDevice()) return;
        final String id = prefs.deviceId(), type = prefs.deviceType();
        io.execute(() -> {
            try {
                Object raw = new Api(this).state(id);
                prefs.lastStatusJson(raw == null ? "" : raw.toString());
                Dryer.Status s = Dryer.parse(raw, type);
                Checker.onStatus(getApplicationContext(), s);
                ui.post(() -> {
                    if (isFinishing() || tState == null) return;
                    render(s, System.currentTimeMillis(), false);
                    if (manual) setMsg("", false);
                    maybeAutoV2(s);
                });
            } catch (Exception e) {
                String m = Api.friendly(e);
                ui.post(() -> {
                    if (isFinishing() || tState == null) return;
                    if (lastStatus == null) { tState.setText("연결 안 됨"); }
                    tUpdated.setText(m);
                    tUpdated.setTextColor(cDanger);
                    ui.postDelayed(() -> { if (tUpdated != null) tUpdated.setTextColor(cSub); }, 5000);
                });
            }
        });
    }

    // ---------------------------------------------------------------- 명령

    private View cmd(String text, boolean primary, String mode) {
        View b = button(text, primary, v -> {
            if ("POWER_OFF".equals(mode) && lastStatus != null && Dryer.active(lastStatus.state)) {
                new AlertDialog.Builder(this)
                        .setMessage("건조 중이에요. 전원을 끌까요?")
                        .setPositiveButton("끄기", (d, w) -> sendMode(mode, text))
                        .setNegativeButton("취소", null)
                        .show();
            } else sendMode(mode, text);
        });
        commandButtons.add(b);
        return b;
    }

    private void sendMode(String mode, String text) {
        JSONObject p = new JSONObject();
        try { p.put("operation", new JSONObject().put("dryerOperationMode", mode)); } catch (Exception ignored) { }
        send(p, text, mode);
    }

    private void pickHours(boolean start) {
        int min = start ? profile.startMin : profile.stopMin;
        int max = start ? profile.startMax : profile.stopMax;
        NumberPicker np = new NumberPicker(this);
        np.setMinValue(min);
        np.setMaxValue(max);
        np.setValue(Math.min(max, Math.max(min, 3)));
        String[] labels = new String[max - min + 1];
        for (int i = min; i <= max; i++) labels[i - min] = i + "시간 후";
        np.setDisplayedValues(labels);
        np.setWrapSelectorWheel(false);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(np);
        new AlertDialog.Builder(this)
                .setTitle(start ? "몇 시간 후에 시작할까요?" : "몇 시간 후에 끝낼까요?")
                .setView(box)
                .setPositiveButton("예약", (d, w) -> {
                    JSONObject p = new JSONObject();
                    try {
                        p.put("timer", new JSONObject().put(start ? "relativeHourToStart" : "relativeHourToStop", np.getValue()));
                    } catch (Exception ignored) { }
                    send(p, np.getValue() + "시간 후 " + (start ? "시작" : "종료") + " 예약", null);
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void send(JSONObject payload, String what, String mode) {
        if (busy) return;
        busy = true;
        setButtons(false);
        setMsg(what + " 보내는 중…", false);
        final JSONObject body = Dryer.wrap(prefs.deviceType(), payload);
        final String id = prefs.deviceId();
        io.execute(() -> {
            try {
                new Api(this).control(id, body);
                // 앱에서 직접 멈추거나 끈 경우엔 '완료' 알림을 띄우지 않는다
                if ("STOP".equals(mode) || "POWER_OFF".equals(mode)) prefs.lastState("USER");
                ui.post(() -> {
                    busy = false;
                    setButtons(true);
                    setMsg(what + " 완료", false);
                    ui.postDelayed(() -> refresh(false), 2000);
                    ui.postDelayed(() -> refresh(false), 7000);
                });
            } catch (Exception e) {
                String m = Api.friendly(e);
                ui.post(() -> {
                    busy = false;
                    setButtons(true);
                    setMsg(m, true);
                });
            }
        });
    }

    private void setButtons(boolean on) {
        for (View v : commandButtons) { v.setEnabled(on); v.setAlpha(on ? 1f : 0.5f); }
    }

    private void setMsg(String m, boolean err) {
        if (tMsg == null) return;
        tMsg.setText(m);
        tMsg.setTextColor(err ? cDanger : cSub);
        tMsg.setVisibility(m.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ---------------------------------------------------------------- 설정 메뉴

    private void settingsMenu() {
        String[] items = {"지금 새로고침", "건조기 다시 선택", "기능 정보 다시 받기", "토큰 다시 입력(초기화)",
                v2.loggedIn() ? "추가 정보 로그아웃" : "추가 정보 켜기(LG 로그인)", "추가 정보 로그 복사"};
        new AlertDialog.Builder(this)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: refresh(true); break;
                        case 1: prefs.device("", "건조기", ""); usageSp().edit().clear().apply(); Checker.schedulePeriodic(this); show(); break;
                        case 2: prefs.profile(""); loadProfile(); toast("기능 정보를 다시 받는 중이에요"); break;
                        case 3:
                            new AlertDialog.Builder(this)
                                    .setMessage("저장된 토큰과 건조기 선택을 지울까요?")
                                    .setPositiveButton("지우기", (dd, ww) -> {
                                        prefs.clearAll();
                                        usageSp().edit().clear().apply();
                                        Checker.schedulePeriodic(this);
                                        show();
                                    })
                                    .setNegativeButton("취소", null).show();
                            break;
                        case 4:
                            if (v2.loggedIn()) { v2.logout(); show(); toast("추가 정보 연결을 해제했어요"); }
                            else v2LoginDialog();
                            break;
                        case 5: copyV2Log(); break;
                    }
                }).show();
    }

    // ---------------------------------------------------------------- 사용 기록 (공식 API)

    private View buildUsageCard() {
        if (usageYear == 0) usageYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        LinearLayout c = card();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label("건조 사용 기록"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView tag = sub("공식");
        tag.setTextSize(12);
        head.addView(tag);
        c.addView(head);

        LinearLayout yr = new LinearLayout(this);
        yr.setGravity(Gravity.CENTER_VERTICAL);
        TextView prev = arrow("‹", v -> { usageYear--; renderUsageCached(); loadUsage(false); });
        uYear = new TextView(this);
        uYear.setTextColor(cText);
        uYear.setTextSize(17);
        uYear.setGravity(Gravity.CENTER);
        TextView next = arrow("›", v -> {
            int now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
            if (usageYear < now) { usageYear++; renderUsageCached(); loadUsage(false); }
        });
        yr.addView(prev);
        yr.addView(uYear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        yr.addView(next);
        c.addView(yr, lp(0, 6, 0, 0));

        uTotal = body("");
        uTotal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        c.addView(uTotal, lp(0, 4, 0, 0));
        chart = new BarChart(this, night ? 0xFF4DB6AC : 0xFF26A69A, cPrimary, cTrack, cSub);
        chart.setOnSelect(i -> showUsageSel(i));
        c.addView(chart, lp(0, 8, 0, 0));
        uSel = body("");
        c.addView(uSel, lp(0, 4, 0, 0));
        uNote = sub("");
        uNote.setTextSize(13);
        c.addView(uNote, lp(0, 6, 0, 0));
        View b = button("다시 받기", false, v -> loadUsage(true));
        c.addView(b, lp(0, 10, 0, 0));
        renderUsageCached();
        loadUsage(false);
        return c;
    }

    private TextView arrow(String t, View.OnClickListener l) {
        TextView a = new TextView(this);
        a.setText(t);
        a.setTextSize(26);
        a.setTextColor(cPrimary);
        a.setPadding(dp(16), 0, dp(16), dp(2));
        a.setOnClickListener(l);
        return a;
    }

    private android.content.SharedPreferences usageSp() {
        return getSharedPreferences("usage", MODE_PRIVATE);
    }

    private void renderUsageCached() {
        if (uYear == null) return;
        uYear.setText(usageYear + "년");
        String cached = usageSp().getString("y" + usageYear, "");
        String unit = usageSp().getString("unit", "회");
        usageUnit = unit;
        double[] vals = new double[12];
        boolean has = false;
        if (!cached.isEmpty()) {
            try {
                JSONArray a = new JSONArray(cached);
                for (int i = 0; i < 12 && i < a.length(); i++) vals[i] = a.optDouble(i, 0);
                has = true;
            } catch (Exception ignored) { }
        }
        usageVals = vals;
        String[] labels = new String[12];
        for (int i = 0; i < 12; i++) labels[i] = String.valueOf(i + 1);
        chart.setData(vals, labels);
        chart.setSelected(-1);
        uSel.setText("");
        if (has) {
            double t = 0;
            for (double v : vals) t += v;
            uTotal.setText("일 년 사용량  " + BarChart.fmt(t) + unit);
            long at = usageSp().getLong("t" + usageYear, 0);
            uNote.setText(at > 0 ? new SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(new Date(at)) + " 기준 · 막대를 누르면 그 달 횟수를 보여줘요" : "");
        } else {
            uTotal.setText("");
            String unsupported = usageSp().getString("unsupported", "");
            uNote.setText(unsupported.isEmpty() ? "불러오는 중…" : unsupported);
        }
    }

    private void showUsageSel(int i) {
        if (usageVals == null || i < 0 || i >= usageVals.length) return;
        uSel.setText((i + 1) + "월  " + BarChart.fmt(usageVals[i]) + usageUnit);
    }

    /** 공식 API로 월별 사용 기록을 받는다. 자동은 1시간에 한 번만. */
    private void loadUsage(boolean force) {
        if (usageBusy || !hasDevice()) return;
        final int year = usageYear;
        android.content.SharedPreferences up = usageSp();
        long age = System.currentTimeMillis() - up.getLong("t" + year, 0);
        int nowYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        boolean stale = up.getString("y" + year, "").isEmpty() || (year == nowYear && age > 3600_000L);
        if (!force && !stale) return;
        if (!force && !up.getString("unsupported", "").isEmpty()
                && System.currentTimeMillis() - up.getLong("checkedAt", 0) < 24 * 3600_000L) return;
        usageBusy = true;
        if (uNote != null) uNote.setText("받는 중…");
        final String id = prefs.deviceId();
        io.execute(() -> {
            String err = null;
            try {
                Api api = new Api(this);
                // 1) 지원 항목 (하루 한 번)
                String props = up.getString("props", "");
                if (props.isEmpty() || force || System.currentTimeMillis() - up.getLong("checkedAt", 0) > 24 * 3600_000L) {
                    JSONObject prof = api.energyProfile(id);
                    JSONObject res = prof.optJSONObject("result");
                    JSONArray arr = res == null ? null : res.optJSONArray("property");
                    JSONArray names = new JSONArray();
                    if (arr != null) for (int i = 0; i < arr.length(); i++) {
                        Object o = arr.opt(i);
                        if (o instanceof String) names.put(o);
                        else if (o instanceof JSONObject) {
                            String n = ((JSONObject) o).optString("property", ((JSONObject) o).optString("name", ""));
                            if (!n.isEmpty()) names.put(n);
                        }
                    }
                    props = names.toString();
                    up.edit().putString("props", props).putLong("checkedAt", System.currentTimeMillis()).apply();
                }
                JSONArray names = new JSONArray(props);
                if (names.length() == 0) {
                    up.edit().putString("unsupported", "이 건조기는 LG 공식 API로 사용 기록을 주지 않아요. (로그에 확인 결과가 있어요)")
                            .putLong("checkedAt", System.currentTimeMillis()).apply();
                } else {
                    // 2) 횟수 항목을 우선 고른다
                    String prop = names.optString(0);
                    for (int i = 0; i < names.length(); i++) {
                        String n = names.optString(i).toLowerCase(Locale.ROOT);
                        if (n.contains("count") || n.contains("cycle")) { prop = names.optString(i); break; }
                    }
                    String pl = prop.toLowerCase(Locale.ROOT);
                    String unit = pl.contains("count") || pl.contains("cycle") ? "회" : pl.contains("energy") ? "Wh" : "";
                    java.util.Calendar cal = java.util.Calendar.getInstance();
                    int endMonth = year == cal.get(java.util.Calendar.YEAR) ? cal.get(java.util.Calendar.MONTH) + 1 : 12;
                    JSONArray list = api.energyUsage(id, prop, "MONTHLY",
                            String.format(Locale.US, "%04d01", year), String.format(Locale.US, "%04d%02d", year, endMonth));
                    double[] vals = new double[12];
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject it = list.optJSONObject(i);
                        if (it == null) continue;
                        int month = -1;
                        java.util.Iterator<String> ks = it.keys();
                        while (ks.hasNext()) {
                            String k = ks.next();
                            String v = it.optString(k, "");
                            if (v.matches("\\d{6}(\\d{2})?") && v.startsWith(String.valueOf(year))) {
                                month = Integer.parseInt(v.substring(4, 6));
                            }
                        }
                        if (month < 1 || month > 12) month = i + 1;   // 날짜 항목이 없으면 순서대로
                        vals[month - 1] += it.optDouble(prop, 0);
                    }
                    JSONArray out = new JSONArray();
                    for (double v : vals) out.put(v);
                    up.edit().putString("y" + year, out.toString()).putLong("t" + year, System.currentTimeMillis())
                            .putString("unit", unit).remove("unsupported").apply();
                }
            } catch (Exception e) {
                err = Api.friendly(e);
                V2.log("사용 기록 실패: " + e.getClass().getSimpleName() + " " + e.getMessage());
                if (e instanceof Api.ApiException) {
                    String code = ((Api.ApiException) e).code;
                    if (code.equals("1220") || code.equals("2201") || code.equals("1219") || code.equals("2101")
                            || code.equals("1221") || code.equals("2202") || code.equals("1305") || code.equals("1309")) {
                        up.edit().putString("unsupported", "이 건조기는 LG 공식 API로 사용 기록을 주지 않아요. (" + err + ")")
                                .putLong("checkedAt", System.currentTimeMillis()).apply();
                    }
                }
            }
            final String fe = err;
            ui.post(() -> {
                usageBusy = false;
                if (uNote == null || isFinishing()) return;
                if (year == usageYear) renderUsageCached();
                if (fe != null && usageSp().getString("unsupported", "").isEmpty()) uNote.setText(fe);
            });
        });
    }

    // ---------------------------------------------------------------- 추가 정보 (비공식)

    private View buildV2Card() {
        LinearLayout c = card();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label("추가 정보"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView tag = sub("비공식");
        tag.setTextSize(12);
        head.addView(tag);
        c.addView(head);
        v2Box = new LinearLayout(this);
        v2Box.setOrientation(LinearLayout.VERTICAL);
        c.addView(v2Box, lp(0, 8, 0, 0));
        v2Note = sub("");
        v2Note.setTextSize(13);
        c.addView(v2Note, lp(0, 6, 0, 0));
        if (!v2.loggedIn()) {
            v2Note.setText("코스·건조 정도 같은 정보는 공식 API에 없어서, ThinQ 앱이 쓰는 서버에 LG 계정으로 로그인해 받아와요. "
                    + "LG가 막을 수 있는 비공식 방식이고, 차단을 피하려고 5분에 한 번만 받아요.");
            v2Btn = button("켜기 (LG 계정 로그인)", false, v -> v2LoginDialog());
        } else {
            v2Btn = button("다시 받기", false, v -> fetchV2(true));
            renderV2Cached();
        }
        c.addView(v2Btn, lp(0, 10, 0, 0));
        return c;
    }

    private void renderV2Cached() {
        String cached = v2.cachedItems();
        if (cached.isEmpty()) {
            setV2Items(null);
            v2Note.setText("건조가 시작되면 자동으로 받아와요. 지금 보려면 '다시 받기'를 누르세요.");
        } else {
            setV2Items(V2.parseCached(cached));
            String t = new SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(new Date(v2.cachedAt()));
            boolean running = lastStatus != null && (Dryer.active(lastStatus.state) || "PAUSE".equals(lastStatus.state));
            v2Note.setText(t + " 기준" + (v2.cachedWhileRunning() && !running ? " (지난 건조)" : ""));
        }
        updateV2Button();
    }

    private void setV2Items(List<V2.Item> items) {
        v2Box.removeAllViews();
        if (items == null) return;
        for (V2.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            TextView l = sub(it.label);
            l.setTextSize(15);
            row.addView(l, new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView v = body(it.value);
            v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            v2Box.addView(row, lp(0, 4, 0, 0));
        }
    }

    private void updateV2Button() {
        if (v2Btn == null || !v2.loggedIn()) return;
        long w = v2.waitMs();
        boolean on = !v2Busy && w == 0;
        v2Btn.setEnabled(on);
        v2Btn.setAlpha(on ? 1f : 0.5f);
        ((TextView) v2Btn).setText(v2Busy ? "받는 중…" : w > 0 ? ((w + 59_999) / 60_000) + "분 뒤 다시 받을 수 있어요" : "다시 받기");
        if (w > 0 && !v2Busy) {
            ui.removeCallbacks(v2Tick);
            ui.postDelayed(v2Tick, Math.min(w, 30_000));
        }
    }

    private final Runnable v2Tick = this::updateV2Button;

    /** 건조가 시작되면 한 번만 자동으로 받는다 (LG 차단 방지) */
    private void maybeAutoV2(Dryer.Status s) {
        if (!v2.loggedIn() || v2Busy) return;
        boolean running = Dryer.active(s.state) || "PAUSE".equals(s.state) || "RESERVED".equals(s.state);
        if (!running) {
            if (v2.fetchedForRun()) v2.fetchedForRun(false);
            return;
        }
        if (v2.fetchedForRun()) return;
        if (System.currentTimeMillis() - v2.lastFetch() < V2.AUTO_INTERVAL_MS) return;
        fetchV2(false);
    }

    private void fetchV2(boolean manual) {
        if (v2Busy) return;
        v2Busy = true;
        updateV2Button();
        final String alias = prefs.deviceName();
        final boolean running = lastStatus != null && (Dryer.active(lastStatus.state) || "PAUSE".equals(lastStatus.state));
        io.execute(() -> {
            try {
                List<V2.Item> items = v2.fetch(alias, manual, running);
                if (running) v2.fetchedForRun(true);
                ui.post(() -> {
                    v2Busy = false;
                    if (v2Box == null || isFinishing()) return;
                    setV2Items(items);
                    v2Note.setText(new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date()) + " 기준");
                    updateV2Button();
                });
            } catch (Exception e) {
                String m = V2.friendly(e);
                ui.post(() -> {
                    v2Busy = false;
                    if (v2Box == null || isFinishing()) return;
                    if (!v2.loggedIn()) { show(); toast(m); return; }
                    v2Note.setText(m);
                    v2Note.setTextColor(cDanger);
                    ui.postDelayed(() -> { if (v2Note != null) v2Note.setTextColor(cSub); }, 8000);
                    updateV2Button();
                });
            }
        });
    }

    private static final int REQ_LOGIN = 7;

    private void v2LoginDialog() {
        new AlertDialog.Builder(this)
                .setTitle("추가 정보 켜기")
                .setMessage("LG 계정 로그인 페이지가 열려요. ThinQ 앱과 같은 계정으로 로그인하면 끝이에요.\n\n"
                        + "아이디·비밀번호는 LG 페이지에만 입력되고, 이 앱은 로그인 토큰만 받아 이 폰에 보관해요. "
                        + "LG가 언제든 막을 수 있는 비공식 방식이에요.")
                .setPositiveButton("로그인 페이지 열기", (d, w) -> openLoginPage())
                .setNegativeButton("취소", null)
                .setNeutralButton("로그 복사", (d, w) -> copyV2Log())
                .show();
    }

    private void openLoginPage() {
        toast("LG 로그인 페이지를 여는 중…");
        io.execute(() -> {
            try {
                String url = v2.loginUrl();
                String cb = v2.callbackPrefix();
                ui.post(() -> startActivityForResult(new Intent(this, LoginActivity.class)
                        .putExtra(LoginActivity.EXTRA_URL, url)
                        .putExtra(LoginActivity.EXTRA_CALLBACK, cb), REQ_LOGIN));
            } catch (Exception e) {
                String m = V2.friendly(e);
                ui.post(() -> showV2Error(m));
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_LOGIN || res != RESULT_OK || data == null) return;
        String result = data.getStringExtra(LoginActivity.EXTRA_RESULT);
        if (result == null) return;
        toast("로그인 확인 중…");
        io.execute(() -> {
            try {
                v2.loginWithCallback(result);
                ui.post(() -> {
                    toast("추가 정보를 켰어요");
                    show();
                    fetchV2(false);
                });
            } catch (Exception e) {
                String m = V2.friendly(e);
                ui.post(() -> showV2Error(m));
            }
        });
    }

    private void showV2Error(String m) {
        new AlertDialog.Builder(this)
                .setTitle("추가 정보 로그인 실패")
                .setMessage(m)
                .setPositiveButton("확인", null)
                .setNeutralButton("로그 복사", (d, w) -> copyV2Log())
                .show();
    }

    private void copyV2Log() {
        String text = V2.logText(this);
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("DryerLite log", text));
            toast("로그를 복사했어요 (아이디·토큰은 가려져 있어요)");
        }
    }

    private void askNotifyPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    // ================================================================ UI 도우미

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout page() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(18), dp(20), dp(18), dp(28));
        return l;
    }

    private ScrollView scroll(View content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(content);
        return s;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable g = new GradientDrawable();
        g.setColor(cCard);
        g.setCornerRadius(dp(22));
        l.setBackground(g);
        return l;
    }

    private TextView title(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(cText);
        t.setTextSize(24);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(cText);
        t.setTextSize(16);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private TextView body(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(cText);
        t.setTextSize(15);
        t.setLineSpacing(dp(3), 1f);
        return t;
    }

    private TextView sub(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(cSub);
        t.setTextSize(14);
        t.setLineSpacing(dp(2), 1f);
        return t;
    }

    private EditText input(String hint, boolean caps) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(cText);
        e.setHintTextColor(cSub);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(caps ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        GradientDrawable g = new GradientDrawable();
        g.setColor(cTrack);
        g.setCornerRadius(dp(12));
        e.setBackground(g);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        return e;
    }

    private View button(String text, boolean primary, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(primary ? cOnPrimary : cPrimary);
        b.setPadding(dp(12), dp(14), dp(12), dp(14));
        GradientDrawable g = new GradientDrawable();
        g.setColor(primary ? cPrimary : (night ? 0xFF262A3A : 0xFFE8ECFF));
        g.setCornerRadius(dp(16));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(16));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x40FFFFFF : 0x203D5AFE), g, mask));
        b.setClickable(true);
        b.setFocusable(true);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lp(int l, int t, int r, int bo) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(l), dp(t), dp(r), dp(bo));
        return p;
    }

    private LinearLayout.LayoutParams weight(int left, int right) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        p.setMargins(dp(left), 0, dp(right), 0);
        return p;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
