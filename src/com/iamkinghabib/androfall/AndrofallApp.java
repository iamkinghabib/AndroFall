package com.iamkinghabib.androfall;

import android.app.Application;
import android.content.Context;

import java.io.File;
import java.io.FileWriter;

/**
 * Crash guard. 0.0.10 crashed on launch on Master's Redmi and left no
 * log, so the cause could not be read. Now every uncaught crash is
 * written to crash.txt in app storage and shown in Activity next open,
 * and MainActivity catches launch failures itself so the app opens.
 */
public class AndrofallApp extends Application {

    private static boolean handlerInstalled = false;

    /** Installed from MainActivity.onCreate (0.0.12: no Application
     *  class in the manifest, matching the working 0.0.9 shape). */
    public static synchronized void installCrashHandler(final Context app) {
        if (handlerInstalled) return;
        handlerInstalled = true;
        final Context ctx = app.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
                new Thread.UncaughtExceptionHandler() {
                    @Override
                    public void uncaughtException(Thread thread, Throwable t) {
                        try { recordCrash(ctx, t); }
                        catch (Throwable ignored) { }
                        if (previous != null) {
                            previous.uncaughtException(thread, t);
                        }
                    }
                });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashHandler(this);
    }

    public static void recordCrash(Context c, Throwable t) {
        try {
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            File f = new File(c.getFilesDir(), "crash.txt");
            FileWriter w = new FileWriter(f, false);
            w.write(sw.toString());
            w.close();
            LogBook.add("Crash saved: " + t);
        } catch (Throwable ignored) {
        }
    }

    /** First lines of the saved crash, or null. Clears it after reading. */
    public static String lastCrash(Context c) {
        try {
            File f = new File(c.getFilesDir(), "crash.txt");
            if (!f.exists()) return null;
            byte[] buf = new byte[(int) Math.min(f.length(), 600)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(buf);
            in.close();
            f.delete();
            if (n <= 0) return null;
            return new String(buf, 0, n, "UTF-8").replace('\n', ' ');
        } catch (Throwable ignored) {
            return null;
        }
    }
}
