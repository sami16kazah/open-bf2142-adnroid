package io.github.sami16kazah.openbf2142;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * "Add mods" with installers (tools/test_mod_import.sh).
 *   ModImportTest <folder of tools/make_test_installers.py>      the variants, whole and broken
 *   ModImportTest add <game folder> <archive>                    a real one; prints what was added and how long it took
 *   ModImportTest move|copy <game folder> <mod's folder>         a real mod's folder; move EMPTIES it
 * and with folders that are moved or copied, with the app ended at every step of a move.
 */
public final class ModImportTest {
    private static int checks, failed;

    private static void check(String what, boolean ok) {
        checks++;
        if (!ok) failed++;
        System.out.println((ok ? "ok      " : "FAILED  ") + what);
    }

    private static List<String> files(File dir) throws Exception {
        List<String> out = new ArrayList<>();
        if (dir.exists()) try (Stream<Path> s = Files.walk(dir.toPath())) {
            s.filter(Files::isRegularFile).forEach(p -> out.add(dir.toPath().relativize(p).toString()));
        }
        out.sort(null);
        return out;
    }

    private static String result;

    private static ModImport add(File game, File archive) {
        ModImport m = new ModImport(null, game, text -> { });
        try {
            m.fromArchive(() -> new FileInputStream(archive), archive.getName());
            result = m.summary();
        } catch (Exception e) {
            result = "Stopped: " + e.getMessage();
        }
        return m;
    }

    private static boolean same(File a, File b) throws Exception { return Arrays.equals(Files.readAllBytes(a.toPath()), Files.readAllBytes(b.toPath())); }

    /** The app is ended here: nothing after it runs, as when Android closes it. */
    private static final class Ended extends Error { }

    /** A folder on the PC in place of the phone's picked one. Counts its steps, and can end the app at one. */
    private static final class Folder extends SourceFolder {
        final File dir;
        int steps, end = -1;
        boolean fixed, whole;                                  // nothing can be deleted / a file cannot be shortened
        Runnable after = () -> { };

        Folder(File dir) { this.dir = dir; }

        private void step() {
            after.run();
            if (steps++ == end) throw new Ended();
        }

        private static Node node(File f) { return new Node(f.getPath(), f.getName(), f.isDirectory(), f.isDirectory() ? -1 : f.length()); }

        @Override Node root() { return node(dir); }

        @Override List<Node> list(String id) {
            List<Node> out = new ArrayList<>();
            File[] kids = new File(id).listFiles();
            Arrays.sort(kids);
            for (File k : kids) out.add(node(k));
            return out;
        }

        @Override InputStream open(Node file) throws IOException { return new FileInputStream(file.id); }

        @Override Tail tail(Node file) throws IOException {
            if (whole) throw new IOException("read only");
            RandomAccessFile f = new RandomAccessFile(file.id, "rw");
            return new Tail() {
                @Override public long length() throws IOException { return f.length(); }

                @Override public void read(long at, byte[] to, int bytes) throws IOException {
                    f.seek(at);
                    f.readFully(to, 0, bytes);
                }

                @Override public void cut(long length) throws IOException {
                    step();
                    f.setLength(length);
                    step();
                }

                @Override public void close() throws IOException { f.close(); }
            };
        }

        @Override boolean delete(Node file) {
            step();
            boolean gone = !fixed && new File(file.id).delete();
            step();
            return gone;
        }
    }

    private static ModImport look(File game, Folder from) {
        ModImport m = new ModImport(null, game, text -> { });
        try {
            m.look(from);
            result = m.nothing() ? m.summary() : m.names();
        } catch (Exception e) {
            result = "Stopped: " + e.getMessage();
        }
        return m;
    }

    private static ModImport take(File game, Folder from, boolean move) {
        ModImport m = look(game, from);
        if (!m.nothing()) try {
            m.take(move);
            result = m.summary();
        } catch (Exception e) {
            result = "Stopped: " + e.getMessage();
        }
        return m;
    }

    private static void copy(File from, File to) throws Exception {
        to.mkdirs();
        for (File k : from.listFiles())
            if (k.isDirectory()) copy(k, new File(to, k.getName())); else Files.copy(k.toPath(), new File(to, k.getName()).toPath());
    }

    private static boolean equal(File a, File b) throws Exception {
        if (!files(a).equals(files(b))) return false;
        for (String f : files(a)) {
            try (InputStream x = Files.newInputStream(new File(a, f).toPath()); InputStream y = Files.newInputStream(new File(b, f).toPath())) {
                byte[] p = new byte[1 << 20], q = new byte[1 << 20];
                for (int n; (n = x.read(p)) > 0; ) {
                    for (int got = 0, m; got < n; got += m) if ((m = y.read(q, got, n - got)) <= 0) return false;
                    if (!Arrays.equals(Arrays.copyOf(p, n), Arrays.copyOf(q, n))) return false;
                }
                if (y.read() >= 0) return false;
            }
        }
        return true;
    }

    private static long used(File dir) {
        try {
            Process p = new ProcessBuilder("du", "-s", "--block-size=1", dir.getPath()).start();
            return Long.parseLong(new java.util.Scanner(p.getInputStream()).next());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static File write(File dir, String path, int bytes) throws Exception {
        File f = new File(dir, path);
        f.getParentFile().mkdirs();
        byte[] b = new byte[bytes];
        new java.util.Random(path.hashCode()).nextBytes(b);
        Files.write(f.toPath(), b);
        return f;
    }

    /** Folders: moved, copied, and a move that ends at every one of its steps and goes on. */
    private static void folders() throws Exception {
        File top = Files.createTempDirectory("folders").toFile(), pack = new File(top, "pack"), big = new File(pack, "Big");
        // Big needs parts/Base from the same pack; it has a file of three pieces and one of exactly one piece
        write(big, "mod.desc", 300);
        Files.write(new File(big, "ClientArchives.con").toPath(), "fileManager.mountArchive mods/base/Objects.zip Objects\nfileManager.mountArchive mods/bf2142/Menu.zip Menu\n".getBytes(StandardCharsets.UTF_8));
        write(big, "Objects_client.zip", 2 * SourceFolder.PIECE + 4567);
        write(big, "Levels/One/client.zip", SourceFolder.PIECE);
        write(big, "Levels/One/Info/one.desc", 200);
        write(big, "Levels/Two/server.zip", 3000);
        new File(big, "Empty").mkdirs();
        write(pack, "parts/Base/Objects.zip", 5000);
        File want = new File(top, "want");                     // as they are to be in mods/
        copy(big, new File(want, "Big"));
        copy(new File(pack, "parts/Base"), new File(want, "Base"));
        write(big, "tool.exe", 100);
        write(pack, "readme.txt", 100);
        File base2142 = write(new File(top, "bf2142"), "mod.desc", 10).getParentFile();

        File game = new File(top, "game"), from = new File(top, "from");
        Runnable fresh = () -> {
            try {
                ModImport.deleteTree(game);
                ModImport.deleteTree(from);
                copy(base2142, new File(game, "mods/bf2142"));
                copy(pack, from);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        File mods = new File(game, "mods"), gotBig = new File(mods, "Big"), gotBase = new File(mods, "Base");

        fresh.run();
        ModImport m = look(game, new Folder(from));
        check("a folder: " + result + ", " + m.maps() + " maps", result.equals("Base, Big") && m.maps() == 2 && !m.begun()
                && m.size() == 3L * SourceFolder.PIECE + 4567 + 300 + new File(big, "ClientArchives.con").length() + 200 + 3000 + 5000);
        take(game, new Folder(from), false);
        check("copied: " + result, result.equals("Added Base, Big.") && equal(gotBig, new File(want, "Big"))
                && equal(gotBase, new File(want, "Base")) && equal(from, pack) && game.list().length == 1 && new File(gotBig, "Empty").isDirectory());

        fresh.run();
        write(new File(gotBig, "old"), "gone.txt", 10);        // an older copy is replaced, but not a map only it has
        write(gotBig, "levels/ONE/client.zip", 10);
        write(new File(want, "Big"), "Levels/Mine/server.zip", 77);
        write(gotBig, "levels/Mine/server.zip", 77);
        Files.copy(new File(want, "Big/Levels/Mine/server.zip").toPath(), new File(gotBig, "levels/Mine/server.zip").toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Folder move = new Folder(from);
        final long before = used(from) + used(game);
        final long[] most = new long[1];
        move.after = () -> most[0] = Math.max(most[0], used(from) + used(game));
        take(game, move, true);
        check("moved: " + result, result.equals("Added Base, Big.") && equal(gotBig, new File(want, "Big")) && equal(gotBase, new File(want, "Base"))
                && files(from).toString().equals("[Big/tool.exe, readme.txt]") && game.list().length == 1);
        ModImport.deleteTree(new File(want, "Big/Levels/Mine"));
        ModImport.deleteTree(new File(gotBig, "Levels/Mine"));
        long extra = most[0] - before;
        check("  its extra space: " + (extra >> 20) + " MB at most, for " + (m.size() >> 20) + " MB", extra <= SourceFolder.PIECE + (2 << 20));
        final int steps = move.steps;
        take(game, new Folder(from), true);
        check("  the emptied folder again: " + result, result.startsWith("No mod found") && equal(gotBig, new File(want, "Big")));

        int whole = 0, wrong = 0, lost = 0, asked = 0;
        for (int end = 0; end < steps; end++) {
            fresh.run();
            write(new File(gotBig, "old"), "gone.txt", 10);
            Folder f = new Folder(from);
            f.end = end;
            boolean ended = false;
            try {
                take(game, f, true);
            } catch (Ended e) {
                ended = true;
            }
            // until it is all there, the launcher has the older copy
            if (!ended || !(equal(gotBig, new File(want, "Big")) || new File(gotBig, "old/gone.txt").isFile() && files(gotBig).size() == 1)) wrong++;
            f = new Folder(from);
            m = look(game, f);
            if (m.begun()) asked++;
            if (m.nothing()) whole++;                           // nothing was left to do
            else take(game, f, false);                          // goes on as a move, whatever is asked for
            if (!equal(gotBig, new File(want, "Big")) || !equal(gotBase, new File(want, "Base")) || game.list().length != 1) {
                lost++;
                System.out.println("  ended at step " + end + ": " + result + " " + files(game));
            }
            take(game, new Folder(from), true);                 // and once more: what is there stays
            if (!equal(gotBig, new File(want, "Big")) || !equal(gotBase, new File(want, "Base"))) lost++;
        }
        check("ended at each of " + steps + " steps and gone on: " + lost + " with something lost, " + wrong + " with half a mod to play; "
                + asked + " to go on, " + whole + " done already", lost == 0 && wrong == 0 && asked > steps / 2 && whole > 0);

        fresh.run();
        Folder fixed = new Folder(from);
        fixed.fixed = true;
        take(game, fixed, true);
        check("a folder that nothing can be deleted from: " + result, result.contains("choose Copy") && equal(from, pack)
                && ModImport.unfinished(game).isEmpty() && game.list().length == 1);
        m = look(game, fixed);
        take(game, fixed, false);
        check("  then copied: " + result, !m.begun() && result.equals("Added Base, Big.") && equal(gotBig, new File(want, "Big")) && game.list().length == 1);

        fresh.run();
        Folder sealed = new Folder(from);
        sealed.whole = true;
        take(game, sealed, true);
        check("a folder whose files cannot be shortened: " + result, result.equals("Added Base, Big.") && equal(gotBig, new File(want, "Big"))
                && files(from).toString().equals("[Big/tool.exe, readme.txt]"));

        fresh.run();                                            // stopped, then the whole folder is copied to the phone again
        Folder f = new Folder(from);
        f.end = steps / 2;
        try { take(game, f, true); } catch (Ended e) { }
        check("stopped: " + ModImport.unfinished(game), ModImport.unfinished(game).toString().equals("[Big]"));
        ModImport.deleteTree(from);
        copy(pack, from);
        m = look(game, new Folder(from));
        take(game, new Folder(from), false);
        check("  then copied from a whole folder: " + result, !m.begun() && result.equals("Added Big.") && equal(gotBig, new File(want, "Big"))
                && equal(from, pack) && game.list().length == 1);

        fresh.run();                                            // stopped, then given up
        f = new Folder(from);
        f.end = steps / 2;
        try { take(game, f, true); } catch (Ended e) { }
        ModImport.giveUp(game);
        check("  given up", ModImport.unfinished(game).isEmpty() && game.list().length == 1);

        ModImport.deleteTree(from);
        write(from, "bf2142/mod.desc", 10);
        write(from, "bf2142/ClientArchives.con", 10);
        write(from, "web/mod.desc", 10);
        take(game, new Folder(from), true);
        check("no mod to add: " + result, result.contains("Not replaced: bf2142") && result.contains("Left out: web") && files(from).size() == 3);
        ModImport.deleteTree(top);
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("move") || args[0].equals("copy")) {
            long t = System.nanoTime();
            ModImport m = take(new File(args[1]), new Folder(new File(args[2])), args[0].equals("move"));
            System.out.println(result + " (" + m.maps() + " maps, " + GameFolder.gb(m.size()) + ")\n" + (System.nanoTime() - t) / 1000000 + " ms");
            return;
        }
        if (args[0].equals("add")) {
            long t = System.nanoTime();
            add(new File(args[1]), new File(args[2]));
            System.out.println(result + "\n" + (System.nanoTime() - t) / 1000000 + " ms, memory "
                    + (Runtime.getRuntime().totalMemory() >> 20) + " MB");
            return;
        }
        File in = new File(args[0]), noise = new File(in, "noise"), text = new File(in, "text");
        List<String> wanted = Arrays.asList("AI/AIDefault.ai", "AI/Deep/copy.ai", "AI/Deep/empty.con", "AI/Same folder.ai",
                "ClientArchives.con", "Mod.desc", "Objects.zip");
        for (String kind : new String[] {"stored", "deflate", "raw", "lzma", "solid-deflate", "solid-stored", "solid-lzma", "unicode", "unicode2",
                "standard", "solid-standard"}) {
            File game = Files.createTempDirectory("game").toFile(), mod = new File(game, "mods/Test2");
            add(game, new File(in, kind + ".exe"));
            check(kind + ": " + result, result.equals("Added Test2. Test2 has no maps yet. If they come in a file of their own, add it next."));
            check("  its files", files(new File(game, "mods/Test2")).equals(wanted) && files(game).size() == wanted.size());
            check("  their contents", same(new File(mod, "Objects.zip"), kind.endsWith("standard") ? new File(in, "full") : noise) && same(new File(mod, "AI/AIDefault.ai"), text)
                    && same(new File(mod, "AI/Deep/copy.ai"), text) && new File(mod, "AI/Deep/empty.con").length() == 0);
        }
        for (String kind : new String[] {"maps", "maps-solid"}) {
            File game = Files.createTempDirectory("game").toFile();
            add(game, new File(in, kind + ".exe"));
            check(kind + " without the mod: " + result, result.contains("only more files for TEST2") && files(game).isEmpty());
            add(game, new File(in, "stored.exe"));
            File old = new File(game, "mods/Test2/Levels/Map_One/Info");
            old.mkdirs();
            Files.write(new File(old, "own.txt").toPath(), "stays".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(old.getParentFile(), "Server.zip").toPath(), "old".getBytes(StandardCharsets.UTF_8));
            add(game, new File(in, kind + ".exe"));
            check(kind + ": " + result, result.equals("Added 2 maps for Test2."));
            List<String> now = files(new File(game, "mods/Test2"));
            check("  beside the mod's own files", now.containsAll(wanted) && now.contains("Levels/Map_One/Info/own.txt")
                    && now.contains("Levels/Map_One/Server.zip") && now.contains("Levels/Map_Two/server.zip") && now.contains("mod.png")
                    && now.size() == wanted.size() + 4 && new File(game, "mods").list().length == 1);
            add(game, new File(in, "stored.exe"));
            now = files(new File(game, "mods/Test2"));
            check("  the mod again, its maps stay: " + result, result.equals("Added Test2.") && now.contains("Levels/Map_One/Server.zip")
                    && now.contains("Levels/Map_Two/server.zip") && now.size() == wanted.size() + 3 && game.list().length == 1);
            check("  a newer map file replaces the old one", new File(game, "mods/Test2/Levels/Map_One/Server.zip").length() == 5000);
        }
        String[][] broken = {{"cut", "the file is cut short"}, {"cut-solid", "the file is cut short"}, {"damaged", "the file is damaged"},
                {"damaged-solid", "the file is damaged"}, {"bzip2", "this installer is packed with bzip2"}, {"garbage", "this kind of NSIS installer"}};
        for (String[] b : broken) {
            File game = Files.createTempDirectory("game").toFile();
            add(game, new File(in, b[0] + ".exe"));
            check(b[0] + ": " + result, result.startsWith("Stopped: " + b[1]) && files(game).isEmpty() && game.list().length == 0);
        }
        File outer = Files.createTempDirectory("outer").toFile(), game = new File(outer, "a/b/c/game");
        game.mkdirs();
        add(game, new File(in, "evil.exe"));
        check("names that lead out of the folder: " + result, files(outer).toString().equals(
                "[a/b/c/game/mods/Evil/clientarchives.con, a/b/c/game/mods/Evil/mod.desc]"));
        // a zip still works as before, and now takes maps for a mod as well
        File zip = new File(outer, "mod.zip"), self = new File(outer, "mod.exe");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            for (String n : new String[] {"mods/Zipped/mod.desc", "mods/Zipped/clientarchives.con", "mods/evil/levels/New/server.zip"}) {
                z.putNextEntry(new ZipEntry(n));
                z.write(n.getBytes(StandardCharsets.UTF_8));
            }
        }
        add(game, zip);
        check("zip: " + result, result.equals("Added Zipped, 1 map for Evil. Zipped has no maps yet. If they come in a file of their own, add it next.") && new File(game, "mods/Evil/levels/New/server.zip").isFile());
        byte[] all = new byte[(int) zip.length() + 5000];
        all[0] = 'M'; all[1] = 'Z';
        System.arraycopy(Files.readAllBytes(zip.toPath()), 0, all, 5000, (int) zip.length());
        Files.write(self.toPath(), all);
        add(game, self);
        check("a zip behind a program: " + result, result.startsWith("Added Zipped, 1 map for Evil. "));
        Files.write(self.toPath(), new byte[3000]);
        add(game, self);
        check("neither: " + result, result.startsWith("Stopped: this file holds no zip"));
        folders();
        System.out.println(checks + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
