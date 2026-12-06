package com.bon.dryer;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** 15분마다 건조기 상태를 확인하는 작업 */
public class CheckJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            Checker.checkNow(getApplicationContext());
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
