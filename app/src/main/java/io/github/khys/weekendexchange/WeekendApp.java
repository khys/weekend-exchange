package io.github.khys.weekendexchange;

import android.app.Application;

/** Installs crash recording so failures can be shared via the
 * in-app report button. Nothing leaves the device on its own. */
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
