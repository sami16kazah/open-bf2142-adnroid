package io.github.sami16kazah.openbf2142;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends the log of a game that crashed, froze or ended by an error to the developer (CrashLog.INBOX), never one of a game
 * that ended well, and only when the player agreed: the first crash asks, and the launcher has a switch. Without an inbox address none of it shows.
 */
final class CrashSender {
    static final int ASK = 0, ALWAYS = 1, NEVER = 2;
    /** Each error is sent once; a phone with many different ones stops here for the day (the inbox does too). */
    private static final int MOST_A_DAY = 5;
    private static final long OLDEST = 14L * 24 * 3600 * 1000;
    /** How long Android may take to note how a process ended. */
    private static final long SETTLE = 1500;

    /** A run whose log is worth sending. */
    private static final class Run {
        File log;
        String reason, trace = "";
        /** The log without private words, the mod it ran, and which error it shows (CrashLog.errorOf). */
        String text, mod, error;
    }

    private static boolean busy, asked;

    private CrashSender() {}

    static boolean available() { return !CrashLog.INBOX.isEmpty(); }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("crash-logs", Context.MODE_PRIVATE); }

    static int choice(Context c) { return prefs(c).getInt("choice", ASK); }

    static void choose(Context c, int choice) { prefs(c).edit().putInt("choice", choice).apply(); }

    // ---- when the launcher is back ------------------------------------------------------------------------

    /** Looks for a crash that was not sent yet: sends it, or asks the first time. tell gets a line to show. */
    static void check(Activity a, Consumer<String> tell) {
        if (!available() || busy || choice(a) == NEVER) return;
        busy = true;
        new Thread(() -> {
            Run run = null;
            try {
                Thread.sleep(SETTLE);
                run = newest(a);
            } catch (Exception ignored) {
            }
            final Run found = run;
            a.runOnUiThread(() -> {
                busy = false;
                if (found == null || a.isFinishing() || a.isDestroyed()) return;
                if (choice(a) == ALWAYS) send(a, found, tell);
                else if (!asked) ask(a, found, tell);
            });
        }, "crash log").start();
    }

    static final String WHAT = "The log holds your phone model, Android version, graphics settings, the mod, the map, the "
            + "names of the mod's files and the game's messages. Your player name, passwords, e-mail and network addresses "
            + "are taken out. Only logs of games that ended with a crash or an error are sent. Logs are deleted after 30 days.";

    private static void ask(Activity a, Run run, Consumer<String> tell) {
        asked = true;       // once per launcher start
        new AlertDialog.Builder(a)
                .setTitle("The last game ended with an error. Send its log?")
                .setMessage((CrashLog.fatal(run.text) == null ? "" : "The game stopped with this message: "
                        + CrashLog.fatal(run.text) + "\n\n")
                        + "The log shows the developer what went wrong, so it can be fixed.\n\n" + WHAT
                        + "\n\nYou can change your answer in the launcher.")
                .setPositiveButton("Always send", (d, which) -> {
                    choose(a, ALWAYS);
                    send(a, run, tell);
                })
                .setNeutralButton("Only this one", (d, which) -> send(a, run, tell))
                .setNegativeButton("Never", (d, which) -> choose(a, NEVER))
                .show();
    }

    // ---- finding it -----------------------------------------------------------------------------------------

    /** The newest crash whose error was not sent yet: the last run's, else one that a later start kept. */
    private static Run newest(Activity c) throws Exception {
        File dir = c.getExternalFilesDir(null);
        if (dir == null) return null;
        List<File> logs = new ArrayList<>();
        File[] kept = dir.listFiles((d, name) -> name.startsWith("openbf2142.crash-") && name.endsWith(".log"));
        if (kept != null) {
            Arrays.sort(kept, Collections.reverseOrder());
            logs.addAll(Arrays.asList(kept));
        }
        File last = new File(dir, "openbf2142.log");
        logs.add(0, last);
        List<String> sent = sent(c);
        File game = SetupActivity.gameDir(c);
        CrashLog.Private mine = mine(c);
        for (File log : logs) {
            if (!log.isFile() || System.currentTimeMillis() - log.lastModified() > OLDEST) continue;
            Run run = new Run();
            run.log = log;
            run.reason = CrashLog.crashLine(log);
            if (log == last) exit(c, run);
            if (run.reason == null) continue;
            run.reason = CrashLog.clean(run.reason, mine);
            run.text = CrashLog.read(log, mine);
            run.mod = CrashLog.modOf(run.text, SetupActivity.mod(game));
            run.error = CrashLog.errorOf(run.text, run.reason, run.mod);
            if (!sent.contains(run.error)) return run;
        }
        return null;
    }

    /** How Android says the last game process ended. Being ended in the background is normal, not a crash. */
    private static void exit(Context c, Run run) {
        if (Build.VERSION.SDK_INT < 30) return;
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        for (ApplicationExitInfo e : am.getHistoricalProcessExitReasons(null, 0, 8)) {
            if (e.getProcessName() == null || !e.getProcessName().endsWith(":game")) continue;
            if (e.getTimestamp() + 10_000 < run.log.lastModified()) return;      // an earlier run; this log's still plays
            boolean seen = e.getImportance() <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
            String how = null;
            switch (e.getReason()) {
                case ApplicationExitInfo.REASON_EXIT_SELF: how = e.getStatus() != 0 && e.getStatus() != GameActivity.RESTART ? "quit with error " + e.getStatus() : null; break;
                case ApplicationExitInfo.REASON_CRASH: how = "Java crash"; break;
                case ApplicationExitInfo.REASON_CRASH_NATIVE: how = "native crash"; break;
                case ApplicationExitInfo.REASON_ANR: how = "not responding"; break;
                case ApplicationExitInfo.REASON_LOW_MEMORY: how = seen ? "low memory" : null; break;
                case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: how = seen ? "excessive resource use" : null; break;
                case ApplicationExitInfo.REASON_SIGNALED:
                    how = e.getStatus() != 9 || seen ? "killed by signal " + e.getStatus() : null;
                    break;
                default: break;
            }
            if (how == null) return;
            run.reason = how + (run.reason != null ? ": " + run.reason : "")
                    + (e.getDescription() != null ? " (" + e.getDescription() + ")" : "")
                    + ", memory " + (e.getPss() >> 10) + " MB PSS / " + (e.getRss() >> 10) + " MB resident";
            if (e.getReason() == ApplicationExitInfo.REASON_ANR) {
                // where the game's threads stood when it froze
                try (InputStream in = e.getTraceInputStream()) {
                    if (in != null) {
                        String trace = CrashLog.read(in, new CrashLog.Private());
                        run.trace = trace.substring(0, Math.min(trace.length(), 120_000));
                    }
                } catch (Exception ignored) {
                }
            }
            return;
        }
    }

    private static List<String> sent(Context c) {
        return new ArrayList<>(Arrays.asList(prefs(c).getString("sent", "").split("\n")));
    }

    private static void markSent(Context c, String error) {
        List<String> sent = sent(c);
        sent.add(error);
        while (sent.size() > 60) sent.remove(0);
        prefs(c).edit().putString("sent", String.join("\n", sent)).apply();
    }

    // ---- sending it -----------------------------------------------------------------------------------------

    private static void send(Activity a, Run run, Consumer<String> tell) {
        String today = new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date());
        SharedPreferences p = prefs(a);
        int count = today.equals(p.getString("day", "")) ? p.getInt("count", 0) : 0;
        if (count >= MOST_A_DAY || busy) return;
        busy = true;
        tell.accept("Sending the log...");
        new Thread(() -> {
            String text;
            try {
                String code = CrashLog.newCode();
                CrashLog.Result result = CrashLog.post(CrashLog.INBOX, CrashLog.pack(report(a, run, code)), code);
                if (result != CrashLog.Result.LATER) markSent(a, run.error);
                if (result == CrashLog.Result.SENT) {
                    p.edit().putString("day", today).putInt("count", count + 1).apply();
                    text = "The log was sent. Its code is " + code + ": write it in your message if you report the problem.";
                } else if (result == CrashLog.Result.KNOWN) {
                    text = "The developer already has logs of this error. It was counted, thank you.";
                } else if (result == CrashLog.Result.LATER) {
                    text = "The log could not be sent now. The launcher tries again later.";
                } else text = "The log could not be sent.";
            } catch (Exception e) {
                text = "The log could not be read: " + e.getMessage();
            }
            final String line = text;
            a.runOnUiThread(() -> {
                busy = false;
                if (!a.isDestroyed()) tell.accept(line);
            });
        }, "crash log").start();
    }

    /** The words of the player's own that must not leave the phone: the names, accounts and mails of the profiles. */
    private static CrashLog.Private mine(Context c) {
        CrashLog.Private mine = new CrashLog.Private().name(Settings.load(c).name);
        Pattern set = Pattern.compile("LocalProfile\\.set(\\w*)\\s+\"(.*)\"");
        File[] profiles = ProfileFiles.profiles(new File(c.getExternalFilesDir(null), "home")).listFiles();
        if (profiles != null) for (File profile : profiles) {
            try {
                String text = new String(Files.readAllBytes(new File(profile, "Profile.con").toPath()), StandardCharsets.ISO_8859_1);
                Matcher m = set.matcher(text);
                while (m.find()) {
                    String key = m.group(1);
                    if (key.endsWith("Name") || key.endsWith("Nick") || key.endsWith("Account")) mine.name(m.group(2));
                    else if (key.endsWith("Email")) mine.secret(m.group(2));
                }
            } catch (Exception ignored) {
            }
        }
        return mine;
    }

    private static String report(Activity a, Run run, String code) {
        Settings s = Settings.load(a);
        File[] files = new File(SetupActivity.gameDir(a), "mods/" + run.mod).listFiles();
        if (files != null) Arrays.sort(files);
        return CrashLog.report(code, SetupActivity.buildName(a), SetupActivity.deviceSummary(a), Build.VERSION.RELEASE, run.reason,
                new Date(run.log.lastModified()), run.mod, Graphics.NAMES[s.graphics] + ", bots " + s.bots + ", bot skill "
                + s.botSkill + ", frame limit " + s.fpsCap + ", online " + Settings.ONLINE_NAMES[s.online], files, run.text, run.trace);
    }
}
