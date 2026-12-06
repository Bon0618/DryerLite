package com.bon.dryer;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/**
 * 완료 알림 담당.
 * - 15분마다 도는 주기 작업(JobScheduler)으로 건조 시작을 감지하고
 * - 건조 중이면 예상 종료 시각에 맞춰 알람(AlarmManager)을 걸어 다시 확인한다.
 * 계속 떠 있는 서비스 없이 동작해서 배터리를 거의 쓰지 않는다.
 */
final class Checker {
    private static final String CH_RUN = "running";
    private static final String CH_DONE = "done";
    private static final int ID_RUN = 1, ID_DONE = 2;
    private static final int JOB_ID = 77;

    /** 네트워크에서 상태를 받아 처리한다 (백그라운드 스레드에서 호출) */
    static void checkNow(Context c) {
        Prefs p = new Prefs(c);
        if (p.token().isEmpty() || p.deviceId().isEmpty()) return;
        try {
            Object raw = new Api(c).state(p.deviceId());
            p.lastStatusJson(raw == null ? "" : raw.toString());
            onStatus(c, Dryer.parse(raw, p.deviceType()));
        } catch (Exception e) {
            // 통신 실패: 건조 중이었다면 10분 뒤 다시 확인
            if (p.notifyOn() && (Dryer.active(p.lastState()) || "PAUSE".equals(p.lastState()))) {
                scheduleAlarm(c, 10);
            }
        }
    }

    /** 새 상태를 받았을 때 (앱 화면·백그라운드 공통) */
    static void onStatus(Context c, Dryer.Status s) {
        Prefs p = new Prefs(c);
        String prev = p.lastState();
        String now = s.state;
        p.lastState(now);
        if (!p.notifyOn()) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        ensureChannels(nm);

        boolean wasRunning = Dryer.active(prev) || "PAUSE".equals(prev);

        if (Dryer.active(now)) {
            int remain = s.remainMin;
            postRunning(c, nm, p.deviceName(), Dryer.label(now), remain);
            // 예상 종료 1분 뒤, 단 최대 30분 간격으로 다시 확인 (일시정지·코스 변경 대비)
            int next = remain > 0 ? Math.min(remain + 1, 30) : 10;
            scheduleAlarm(c, next);
            return;
        }
        if ("PAUSE".equals(now)) {
            postRunning(c, nm, p.deviceName(), "일시정지", -1);
            scheduleAlarm(c, 30);
            return;
        }
        nm.cancel(ID_RUN);
        if ("RESERVED".equals(now)) {
            int d = s.startDelayMin > 0 ? Math.min(s.startDelayMin + 1, 60) : 30;
            scheduleAlarm(c, d);
            return;
        }
        cancelAlarm(c);

        if (wasRunning) {
            boolean offAfterRun = ("POWER_OFF".equals(now) || "INITIAL".equals(now)) && Dryer.active(prev);
            if (Dryer.done(now) || offAfterRun) {
                String text = "WRINKLE_CARE".equals(now) || "COOL_DOWN".equals(now)
                        ? "건조가 끝났어요. 지금은 구김 방지 중이에요."
                        : "건조가 끝났어요. 빨래를 꺼내 주세요.";
                postDone(c, nm, p.deviceName() + " 완료", text);
            } else if ("ERROR".equals(now)) {
                String e = s.error.isEmpty() ? "건조기 화면을 확인해 주세요." : Dryer.errorLabel(s.error);
                postDone(c, nm, p.deviceName() + " 오류", e);
            }
        }
    }

    // ------------------------------------------------------------- 알림

    private static void ensureChannels(NotificationManager nm) {
        if (nm.getNotificationChannel(CH_RUN) == null) {
            NotificationChannel ch = new NotificationChannel(CH_RUN, "건조 진행", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("건조 중 남은 시간을 보여줘요");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_DONE) == null) {
            NotificationChannel ch = new NotificationChannel(CH_DONE, "건조 완료", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("건조가 끝나거나 오류가 나면 알려줘요");
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
        }
    }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void postRunning(Context c, NotificationManager nm, String name, String state, int remainMin) {
        Notification.Builder b = new Notification.Builder(c, CH_RUN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(name + " · " + state)
                .setContentIntent(openApp(c))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if (remainMin > 0) {
            long end = System.currentTimeMillis() + remainMin * 60_000L;
            b.setContentText("약 " + Dryer.hm(remainMin) + " 남음")
                    .setWhen(end).setShowWhen(true)
                    .setUsesChronometer(true).setChronometerCountDown(true);
        } else {
            b.setContentText(state).setShowWhen(false);
        }
        nm.notify(ID_RUN, b.build());
    }

    private static void postDone(Context c, NotificationManager nm, String title, String text) {
        Notification n = new Notification.Builder(c, CH_DONE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(c))
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build();
        nm.notify(ID_DONE, n);
    }

    static void cancelNotifications(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.cancel(ID_RUN);
    }

    // ------------------------------------------------------------- 예약 확인

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void scheduleAlarm(Context c, int minutes) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        long at = SystemClock.elapsedRealtime() + Math.max(1, minutes) * 60_000L;
        PendingIntent pi = alarmIntent(c);
        boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        }
    }

    static void cancelAlarm(Context c) {
        c.getSystemService(AlarmManager.class).cancel(alarmIntent(c));
    }

    /** 15분 주기 확인 작업 등록/해제 */
    static void schedulePeriodic(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        Prefs p = new Prefs(c);
        if (!p.notifyOn() || p.token().isEmpty() || p.deviceId().isEmpty()) {
            js.cancel(JOB_ID);
            cancelAlarm(c);
            cancelNotifications(c);
            return;
        }
        if (js.getPendingJob(JOB_ID) != null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, CheckJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60_000L)
                .setPersisted(true)
                .build();
        js.schedule(job);
    }
}
