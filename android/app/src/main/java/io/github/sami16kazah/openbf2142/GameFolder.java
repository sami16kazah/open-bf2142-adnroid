package io.github.sami16kazah.openbf2142;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Takes an installed Battlefield 2142 from a picked folder into the app, by copying or moving it (SourceFolder). */
final class GameFolder {
    static final String[] NEEDED_DIRS = {"mods", "python"};
    private static final String[] OPTIONAL_DIRS = {"Settings", "Admin"};
    /** Beside mods/ in the game folder while files are on their way: the game is not complete (SetupActivity.hasGame). */
    static final String MARK = ".importing";

    interface Progress { void report(long bytes, String file); }

    private final SourceFolder source;
    private final File game;
    private final boolean move;
    private final Progress progress;
    private long taken, shown, largest;

    private GameFolder(SourceFolder source, File game, boolean move, Progress progress) {
        this.source = source;
        this.game = game;
        this.move = move;
        this.progress = progress;
    }

    /** The installed game in a picked folder, itself or up to two folders below it; null without one. */
    static SourceFolder.Node find(SourceFolder source) throws IOException { return find(source, source.root(), 0); }

    private static SourceFolder.Node find(SourceFolder source, SourceFolder.Node dir, int depth) throws IOException {
        List<SourceFolder.Node> kids = source.list(dir.id);
        int hits = 0;
        for (SourceFolder.Node k : kids) if (k.dir && contains(NEEDED_DIRS, k)) hits++;
        if (hits >= NEEDED_DIRS.length) return dir;
        if (depth < 2) for (SourceFolder.Node k : kids) {
            SourceFolder.Node hit = k.dir ? find(source, k, depth + 1) : null;
            if (hit != null) return hit;
        }
        return null;
    }

    /** Copies or moves what the engine needs of the installation in `from` (find). */
    static void take(SourceFolder source, SourceFolder.Node from, File game, boolean move, Progress progress) throws IOException {
        new GameFolder(source, game, move, progress).folder(from);
    }

    /** The bytes of an installation the app would take. */
    static long size(SourceFolder source, SourceFolder.Node from) throws IOException {
        return new GameFolder(source, new File("/nowhere"), false, null).needed(source.list(from.id));
    }

    static long free(File game) {
        File f = game;
        while (!f.exists() && f.getParentFile() != null) f = f.getParentFile();
        return f.getUsableSpace();
    }

    static String gb(long bytes) {
        return bytes >= 1000000000L ? String.format(Locale.ROOT, "%.1f GB", bytes / 1e9) : bytes / 1000000 + " MB";
    }

    private static boolean contains(String[] names, SourceFolder.Node n) {
        for (String s : names) if (s.equalsIgnoreCase(n.name)) return true;
        return false;
    }

    /** What the engine needs of the installation's top folder: these folders, and its files but the Windows programs. */
    private static boolean wanted(SourceFolder.Node k) {
        return k.dir ? contains(NEEDED_DIRS, k) || contains(OPTIONAL_DIRS, k) : !windowsProgram(k);
    }

    private static boolean windowsProgram(SourceFolder.Node k) {
        String n = k.name.toLowerCase(Locale.ROOT);
        return n.endsWith(".exe") || n.endsWith(".dll") || n.endsWith(".ocx") || n.endsWith(".sys");
    }

    private long needed(List<SourceFolder.Node> kids) throws IOException {
        long sum = 0;
        for (SourceFolder.Node k : kids) if (wanted(k)) sum += size(k, new File(game, k.name));
        return sum;
    }

    private void folder(SourceFolder.Node from) throws IOException {
        List<SourceFolder.Node> kids = source.list(from.id);
        if (!game.isDirectory() && !game.mkdirs()) throw new IOException("cannot create " + game);
        long needed = SourceFolder.MOVE_SPACE + (move ? 0 : needed(kids)), free = free(game);
        needed += largest;                                               // a file is replaced once its copy is complete
        if (needed > free)
            throw new IOException("not enough free storage: " + gb(needed) + " are needed, " + gb(free)
                    + " are free" + (move ? "" : " (Move needs less)"));
        File mark = new File(game, MARK);
        if (!mark.exists() && !mark.mkdirs()) throw new IOException("cannot create " + mark);
        for (SourceFolder.Node k : kids) if (wanted(k)) tree(k, new File(game, k.name));
        mark.delete();
    }

    /** What a copy adds to the storage: a file that is in the app already is replaced. */
    private long size(SourceFolder.Node n, File out) throws IOException {
        if (!n.dir) {
            if (windowsProgram(n)) return 0;
            if (out.exists()) largest = Math.max(largest, n.size);
            return Math.max(0, n.size - out.length());
        }
        long sum = 0;
        for (SourceFolder.Node k : source.list(n.id)) sum += size(k, new File(out, k.name));
        return sum;
    }

    private void tree(SourceFolder.Node n, File out) throws IOException {
        if (n.dir) {
            if (!out.isDirectory() && !out.mkdirs()) throw new IOException("cannot create " + out);
            for (SourceFolder.Node k : source.list(n.id)) if (!windowsProgram(k)) tree(k, new File(out, k.name));
            return;
        }
        source.take(n, out, move, bytes -> {
            taken += bytes;
            if (taken - shown < (4 << 20)) return;
            shown = taken;
            progress.report(taken, n.name);
        });
    }
}
