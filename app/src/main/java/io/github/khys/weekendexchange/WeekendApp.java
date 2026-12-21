package io.github.khys.weekendexchange;

import android.app.Application;

/** Installs crash recording. The record is sent automatically on the
 * next launch (kind=crash) and is also included in manual reports. */
public class WeekendApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            ReportLog.recordCrash(this, thread, error);
            if (previous != null) previous.uncaughtException(thread, error);
        });
        ReportLog.log(this, "app start");
    }
}
