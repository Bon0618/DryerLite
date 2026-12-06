package com.bon.dryer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 예상 종료 시각에 깨어나 건조기 상태를 다시 확인한다 */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        PendingResult pr = goAsync();
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                Checker.checkNow(app);
            } finally {
                pr.finish();
            }
        }).start();
    }
}
