package io.github.sami16kazah.openbf2142;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** GameFiles on made-up game folders, and on real ones given as "folder mod" pairs (tools/test_game_files.sh). */
public final class GameFilesTest {
    private static int checks, failed;

    private static void check(String what, boolean ok) {
        checks++;
        if (!ok) failed++;
        System.out.println((ok ? "ok      " : "FAILED  ") + what);
    }

    private static File zip(File f, String comment) throws Exception {
        f.getParentFile().mkdirs();
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f))) {
            for (int i = 0; i < 20; i++) {
                z.putNextEntry(new ZipEntry("folder/file" + i));
                z.write(new byte[1000 + i]);
            }
            if (comment != null) z.setComment(comment);
        }
        return f;
    }

    private static void length(File f, long n) throws Exception {
        f.getParentFile().mkdirs();
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) { r.setLength(n); }
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("game-files").toFile();
        File good = zip(new File(dir, "a/good.zip"), null);
        check("a whole zip", GameFiles.whole(good));
        check("a zip with a comment", GameFiles.whole(zip(new File(dir, "a/comment.zip"), "made by hand PK")));
        File cut = zip(new File(dir, "a/cut.zip"), null);
        for (long n : new long[] {cut.length() - 1, cut.length() - 30, cut.length() / 2, 10, 0}) {
            length(cut, n);
            check("cut to " + n + " bytes", !GameFiles.whole(cut));
        }
        File zeros = zip(new File(dir, "a/zeros.zip"), null);
        long whole = zeros.length();
        length(zeros, whole / 2);
        length(zeros, whole);
        check("the end never arrived (zeros)", !GameFiles.whole(zeros));
        File behind = new File(dir, "a/behind.zip");
        try (FileOutputStream out = new FileOutputStream(behind)) {
            out.write(new byte[5000]);
            out.write(Files.readAllBytes(good.toPath()));
        }
        check("a zip behind something else", GameFiles.whole(behind));
        check("a file that is not there is not reported", GameFiles.whole(new File(dir, "a/none.zip")));

        // a mod on Battlefield 2142, with one cut map; the game itself without its archives
        File game = new File(dir, "game");
        zip(new File(game, "mods/x/Objects_client.zip"), null);
        zip(new File(game, "mods/x/levels/A/server.zip"), null);
        length(zip(new File(game, "mods/x/levels/B/server.zip"), null), 900);
        List<String> mod = GameFiles.problems(game, "x");
        check("only the cut map of a mod: " + mod, mod.size() == 1 && mod.get(0).equals("mods/x/levels/B/server.zip is damaged or not completely copied"));
        new File(game, "mods/bf2142").mkdirs();
        check("Battlefield 2142 without archives", GameFiles.problems(game, "bf2142").size() == 24);
        length(new File(game, "mods/bf2142/Common_client.zip"), 12954247);     // as on a phone that reported it
        check("a short archive", GameFiles.problems(game, "bf2142").contains("mods/bf2142/Common_client.zip has 12 MB, the original 77 MB"));
        length(zip(new File(game, "mods/x/Objects/Soldiers_client.zip"), null), 900);
        mod = GameFiles.problems(game, "x");
        check("a mod's cut archive in Objects, and what the game under it lacks: " + mod.size(), mod.size() == 26
                && mod.contains("mods/x/Objects/Soldiers_client.zip is damaged or not completely copied"));

        for (int i = 0; i + 1 < args.length; i += 2) {
            long start = System.nanoTime();
            List<String> real = GameFiles.problems(new File(args[i]), args[i + 1]);
            check("a real folder, mod " + args[i + 1] + ", " + (System.nanoTime() - start) / 1000000 + " ms: " + real, real.isEmpty());
        }
        System.out.println(checks + " checks, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
