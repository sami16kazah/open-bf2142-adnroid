package io.github.sami16kazah.openbf2142;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Random;

/** CrashLog on a PC (tools/test_crash_log.sh). Arguments: the test inbox's address, and logs of real games to try. */
public final class CrashLogTest {
    private static int checks, failed;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) failed++;
        System.out.println((ok ? "ok   " : "FAIL ") + name);
    }

    private static void same(String name, String want, String got) {
        check(name, want.equals(got));
        if (!want.equals(got)) System.out.println("     want " + want + "\n     got  " + got);
    }

    public static void main(String[] args) throws Exception {
        CrashLog.Private mine = new CrashLog.Private().name("Sgt. Pepper").name("Default").name("x").name(null)
                .secret("hunter22").secret("123");
        String[][] lines = {
            // what the log says, what is sent
            {"chat Someone Else: hello all", "chat <player>"},
            {"host: chat Someone: my mail is x", "host: chat <player>"},
            {"host: client 3 (192.168.1.20:36855) joined as player 1, team 1", "host: client 3 (<address>:36855) joined as player 1, team 1"},
            {"host: client 3 logged in as Some.One (profile 12345)", "host: client 3 logged in as <player>"},
            {"host: client 3 (Some One, profile 12345) refused: the same CD key", "host: client 3 (<player>) refused: the same CD key"},
            {"host: client 3 (Some One): CD key: not checked (let in, as the retail server does)", "host: client 3 (<player>): CD key: not checked (let in, as the retail server does)"},
            {"host: dep: kicking client 3 (Some One) for using modified data", "host: dep: kicking client 3 (<player>) for using modified data"},
            {"host: client 3 kicked for Some One's reserved slot", "host: client 3 kicked for <player>'s reserved slot"},
            {"host: player 4 is Some One", "host: player 4 is <player>"},
            {"host: server: Some One was naughty", "host: server: <text>"},
            {"menu: offline mode: account someone", "menu: offline mode: account <player>"},
            {"menu: login to someone failed: LOCERROR_nologin (122)", "menu: login to <player> failed: LOCERROR_nologin (122)"},
            {"menu: logged in to account someone; soldiers: a b", "menu: logged in to account <player>"},
            {"menu: soldier Some One created; playing as Some One", "menu: soldier <player> created"},
            {"menu: new account someone refused: LOCERROR_taken", "menu: new account <player> refused: LOCERROR_taken"},
            {"menu: asking for the account name of someone", "menu: asking for the account name of <player>"},
            {"menu: profile 0003 for Someone", "menu: profile 0003 for <player>"},
            {"menu: unlock 12 for Someone", "menu: unlock 12 for <player>"},
            {"menu: joining play.example.org:17567", "menu: joining <address>:17567"},
            {"menu: joining: \"Bob's \"best\" server\", Verdun gpm_ti, 6/64 players", "menu: joining: <server>, Verdun gpm_ti, 6/64 players"},
            {"online: fesl: logged in as Someone (user 55, x)", "online: fesl: logged in as <player>"},
            {"online: gpcm: logged in as Someone (profile 5, login ticket ABCD)", "online: gpcm: logged in as <player>"},
            {"online: fesl: acct Login (TID 3) sent: name=someone, x=y", "online: fesl: acct Login (TID 3) sent: <private>"},
            {"logged in as Someone (account someone, offline)", "logged in as <player>"},
            {"join:    115 ms player info queued (data block 1): \"Someone\", no login ticket", "join:    115 ms player info queued (data block 1): <player>"},
            {"join:      1 ms connect sent: play.example.org:17567", "join:      1 ms connect sent: <address>:17567"},
            {"play.example.org:17567: Bob's server, 3 maps", "<address>:17567: <server>, 3 maps"},
            {"play.example.org:17567 did not answer", "<address>:17567 did not answer"},
            {"on Bob's server: the server runs the round", "on <server>: the server runs the round"},
            {"play.example.org is not on this machine or its network; live servers need --online", "<address> is not on this machine or its network; live servers need --online"},
            {"spotted message 0x1f: Some One's call", "spotted message 0x1f: <player>'s call"},
            {"Some One was kicked", "<player> was kicked"},
            {"FATAL ERROR: play.example.org:17567 did not answer", "FATAL ERROR: <address>:17567 did not answer"},
            {"[crash] error: chat Bob: hi", "[crash] error: chat <player>"},
            {"[android] starting: app_process --auto-login Sgt. Pepper --lan 192.168.1.255,255.255.255.255", "[android] starting: app_process --auto-login <player> --lan <address>,<address>"},
            {"a line with hunter22 inside", "a line with <secret> inside"},
            {"mail someone.else+1@mail.example.org now", "mail <mail> now"},
            {"address fe80:0:0:0:1234:5678:9abc:def0 here", "address <address> here"},
            {"open /storage/emulated/0/Android/data/io.github.sami16kazah.openbf2/files/game", "open <storage>/Android/data/io.github.sami16kazah.openbf2/files/game"},
            {"open /storage/1A2B-3C4D/Android/data", "open <storage>/Android/data"},
            // and what must stay as it is
            {"[android] build OpenBF2142 20261228-1258 5246394+, Android 17, SM-S938B, RAM 11112 MB (5263 MB free), graphics High", null},
            {"menu: account service unreachable: nothing answers at 127.0.0.1:18300; without --online the menu signs in", null},
            {"menu: account creation failed: LOCERROR_noconnection (connect 99)", null},
            {"menu: account creation: 12 countries, terms of 3 parts", null},
            {"menu: create server: Bridge_at_Remagen gpm_ti 48, 20 bots", null},
            {"menu: playing as Player (offline)", "menu: playing as <player>"},
            {"playing us_light_soldier at -315.1/247.5/-180.8", null},
            {"player joined team 2; awaiting initial deployment (player 20)", null},
            {"no spawn point for bot 2 (team 2)", null},
            {"host: client 1's moves: 113 ticks without one", null},
            {"gpu: Mali-G68, driver Mali-G68 32.1.0 (v1.r32p1-01bet2), ASTC textures supported", null},
            {"  #05 pc 0x75727c251c libmain.so+0x10bd51c _ZN4dice3hfe2ai12AIObjectUnit4initEv", null},
            {"settings from Profiles/Default, 123 x", null},
            // the details of a crash (android/jni/CrashReport.h)
            {"  thread \"SDLThread\" (12345), signal code 1", null},
            {"  Android says: Scudo ERROR: corrupted chunk header at address 0x200007a2c8f5e10", null},
            {"  the thread's stack is full (stack pointer 0x7a2c8f5e10)", null},
            {"  the address is in [anon:scudo:primary] (rw-p), 0x1f0 after its start, 0x3fe10 before its end", null},
            {"  the address is in no memory of the game: 0x40 after the end of libmain.so (r-xp), 0x10 before base.apk (r--p)", null},
            {"  pc 0000006fbb6e271c  lr 0000006fbb6e254c  sp 0000007a2c8f5e10", null},
            {"  x25 0000000000000000 b400007b1c2d3e4f 0000000000000001 fffffffffffffff8 0000007a2c8f5e80", null},
            {"    thread \"Thread-12\" (12350) crashed too: signal 6, address 0x1a2b", null},
            {"    #03 pc 0x73250e984c [vdso]+0x84c __kernel_rt_sigreturn", null},
        };
        for (String[] l : lines) same(l[0].substring(0, Math.min(60, l[0].length())), l[1] == null ? l[0] : l[1], CrashLog.clean(l[0], mine));

        StringBuilder big = new StringBuilder("[android] mod bf2043\nfirst line\n");
        for (int i = 0; i < 60_000; i++) big.append("line ").append(i).append(" of a long game\n");
        big.append("[crash] signal 11 (Segmentation fault), fault address 0x8\n  #00 pc 0x1 libmain.so+0x1 main\n");
        File file = File.createTempFile("crashlog", ".log");
        file.deleteOnExit();
        Files.write(file.toPath(), big.toString().getBytes(StandardCharsets.UTF_8));
        String cut = CrashLog.read(file, mine);
        check("a long log keeps its start and its end", cut.startsWith("[android] mod bf2043\nfirst line\n") && cut.endsWith("libmain.so+0x1 main\n")
                && cut.contains(" lines left out ...]") && cut.length() < CrashLog.HEAD + CrashLog.TAIL + 100);
        same("the crash line", "[crash] signal 11 (Segmentation fault), fault address 0x8", CrashLog.crashLine(file));
        same("the mod", "bf2043", CrashLog.modOf(cut, "bf2142"));
        same("the mod of an older log", "bf2142", CrashLog.modOf("[android] build\n", "bf2142"));
        File well = File.createTempFile("crashlog", ".log");
        well.deleteOnExit();
        Files.write(well.toPath(), "a game that ended well\n".getBytes(StandardCharsets.UTF_8));
        check("a good end is no crash", CrashLog.crashLine(well) == null);
        check("a missing log is no crash", CrashLog.crashLine(new File("/nonexistent/openbf2142.log")) == null);

        // the same error is one, whatever else differs between two games
        String crash = "[android] build 20261228-1510 0522e97, Android 17\n%s\n[crash] signal 11 (Segmentation fault), fault address %s\n"
                + "  #00 pc 0x%s libmain.so+0x1c283c0 \n  #01 pc 0x2 libsigchain.so+0x7068 _ZN3art\n  #02 pc 0x3 [vdso]+0x848 __kernel_rt_sigreturn\n"
                + "  #03 pc 0x%s libpython3.14.so+%s \n  #04 pc 0x5 libc.so+0x77 abort\n  #05 pc 0x5 libpython3.14.so+0x19583c \n  #06 pc 0x6 libmain.so+0x10bd51c _ZN4dice\n  #07 pc 0x7 libSDL3.so+0x%s \n";
        String one = CrashLog.errorOf(String.format(crash, "map a", "0x8", "71", "72", "0x1f9058", "1"), "native crash: x", "pr");
        same("which error", "20261228-1510 0522e97 | signal 11 libpython3.14.so+0x1f9058 libpython3.14.so+0x19583c libmain.so+0x10bd51c", one);
        same("the same in another game", one, CrashLog.errorOf(String.format(crash, "map b", "0xffff10", "91", "92", "0x1f9058", "2"), "killed by signal 11", "pr"));
        same("the details of a newer build do not make it another error", one, CrashLog.errorOf(String.format(crash, "map a", "0x8", "71", "72", "0x1f9058", "1")
                .replace("  #00 pc", "  thread \"SDLThread\" (12345), signal code 1\n  Android says: Scudo ERROR: x\n  pc 01  lr 02  sp 03\n  #00 pc")
                + "  the other threads:\n    thread \"sound\" (12346)\n    #00 pc 0x1 libopenal.so+0x1 \n    #01 pc 0x2 [vdso]+0x84c __kernel_rt_sigreturn\n    #02 pc 0x3 libSDL3.so+0x4 \n",
                "native crash: x", "pr"));
        check("another place is another error", !one.equals(CrashLog.errorOf(String.format(crash, "map a", "0x8", "71", "72", "0x1f9060", "1"), "native crash: x", "pr")));
        check("another build too", !one.equals(CrashLog.errorOf(String.format(crash, "map a", "0x8", "71", "72", "0x1f9058", "1").replace("-1510", "-1700"), "native crash: x", "pr")));
        same("out of memory", "20261228-1510 0522e97 | low memory, mod bf2043", CrashLog.errorOf("[android] build 20261228-1510 0522e97, x\n", "low memory (lmk), memory 5120 MB PSS", "bf2043"));
        same("a Java error", "b | java.lang.IllegalStateException io.github.sami16kazah.openbf2142.FpsPad.show(FpsPad.java:88)",
                CrashLog.errorOf("[android] build b, x\n[crash] Java, thread main: java.lang.IllegalStateException: 7\n\tat android.view.View.a(View.java:1)\n\tat io.github.sami16kazah.openbf2142.FpsPad.show(FpsPad.java:88)\n", "Java crash", "bf2142"));

        // what the engine said last says what went wrong (AndroidMain.cpp)
        String said = "[android] build b, x\n%s\nno game at /x\n\nFATAL ERROR: no game at /x\n[crash] error: no game at /x\n";
        same("a fatal message", "b | error: no game at /x", CrashLog.errorOf(String.format(said, "map a"), "quit with error 1: x", "bf2142"));
        same("its text", "no game at /x", CrashLog.fatal(String.format(said, "map a")));
        check("no fatal message", CrashLog.fatal("[android] build b, x\n[crash] signal 11\n") == null);

        Random random = new Random(5);
        StringBuilder noise = new StringBuilder("the start\n");
        while (noise.length() < 600_000) noise.append((char) (33 + random.nextInt(90)));
        byte[] packed = CrashLog.pack(noise + "\nthe end");
        check("a log that does not compress still fits (" + packed.length + " bytes)", packed.length <= CrashLog.MAX_BYTES);
        String back = new String(unzip(packed), StandardCharsets.UTF_8);
        check("and keeps its start and its end", back.startsWith("the start\n") && back.endsWith("\nthe end"));
        boolean codes = true;
        for (int i = 0; i < 5000; i++) codes &= CrashLog.newCode().matches("[A-HJ-NP-Z2-9]{6}");
        check("codes the inbox takes", codes);

        if (args.length > 0) {
            check("the inbox takes it", CrashLog.post(args[0] + "/v1/log", CrashLog.pack(report("TEST22", cut)), "TEST22") == CrashLog.Result.SENT);
            String odd = "[android] game folder x\n\u001b[2J \u202e \u0000 \ufeff caf\u00e9 \ud83d\ude00 \ud83d tab\there\n";
            check("odd characters in a game's log do not stop it", CrashLog.post(args[0] + "/v1/log", CrashLog.pack(report("TEST66", odd)), "TEST66") == CrashLog.Result.SENT);
            check("a large one that does not compress", CrashLog.post(args[0] + "/v1/log", CrashLog.pack(report("TEST77", lines(random, 640_000))), "TEST77") == CrashLog.Result.SENT);
            String again = report("TEST9A", "[android] game folder x\n" + String.format(crash, "map a", "0x8", "71", "72", "0x1f9058", "1"));
            check("a new error is kept", CrashLog.post(args[0] + "/v1/log", CrashLog.pack(again), "TEST9A") == CrashLog.Result.SENT);
            check("the same one again is only known", CrashLog.post(args[0] + "/v1/log", CrashLog.pack(again.replace("map a", "map b")), "TEST9A") == CrashLog.Result.KNOWN);
            check("another code than its own is refused", CrashLog.post(args[0] + "/v1/log", CrashLog.pack(report("TEST22", cut)), "TEST88") == CrashLog.Result.REFUSED);
            check("one it refuses is not tried again", CrashLog.post(args[0] + "/v1/log", "no log, only text here".getBytes(), "TEST33") == CrashLog.Result.REFUSED);
            check("a wrong address: later", CrashLog.post(args[0] + "/other", packed, "TEST44") == CrashLog.Result.LATER);
        }
        check("no connection: later", CrashLog.post("http://127.0.0.1:9/v1/log", packed, "TEST55") == CrashLog.Result.LATER);

        for (int i = 1; i < args.length; i++) {
            long from = System.nanoTime();
            String real = CrashLog.read(new File(args[i]), mine);
            String code = CrashLog.newCode();
            byte[] sent = CrashLog.pack(report(code, real));
            System.out.println("     real log " + new File(args[i]).length() + " bytes -> " + real.length() + " -> " + sent.length
                    + " packed, " + (System.nanoTime() - from) / 1_000_000 + " ms, crash: " + CrashLog.crashLine(new File(args[i])));
            check("a real log goes through", args.length == 0 || CrashLog.post(args[0] + "/v1/log", sent, code) == CrashLog.Result.SENT);
        }
        System.out.println(checks + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** A report as CrashSender makes it, with fields as strange as a phone may have them. */
    private static String report(String code, String log) {
        return CrashLog.report(code, "20261228-1510 0522e97+", "Marke & S\u00f6hne X-1, SoC A\nB (c), ABI arm64-v8a, 8 cores", "16 beta",
                "native crash: [crash] signal 11\n (x)", new java.util.Date(0), "bf 2043", "High, bots 32, bot skill 50, all weapons unlocked on",
                new File("/etc").listFiles(), log, "");
    }

    private static String lines(Random random, int length) {
        StringBuilder b = new StringBuilder("[android] game folder x\n");
        while (b.length() < length) {
            for (int i = 0; i < 120; i++) b.append((char) (33 + random.nextInt(90)));
            b.append('\n');
        }
        return b.toString();
    }

    private static byte[] unzip(byte[] packed) throws Exception {
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(packed))) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
