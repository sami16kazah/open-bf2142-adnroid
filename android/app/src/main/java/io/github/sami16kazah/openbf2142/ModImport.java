package io.github.sami16kazah.openbf2142;

import android.content.ContentResolver;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Adds mods to the game folder's mods/: from a picked folder (a mod, a folder of mods, an unpacked installer)
 * or from a .zip, a self-extracting .exe that is a zip (WinZip and 7-Zip SFX installers: the zip after the
 * program at the front) or an NSIS installer ({@link NsisInstaller}). A mod is a folder holding a mod.desc; the folders a mod mounts archives from
 * ("mods/<name>/..." in its ClientArchives.con / ServerArchives.con) are
 * added with it when the picked folder or archive has them. Each mod replaces an older copy only once its
 * own copy is complete; the game itself (bf2142) is never replaced. An archive with only more files for a mod that is
 * already there (maps in an installer of their own) adds them to that mod.
 * Windows programs (.exe, .dll) are left out.
 * A folder is copied, or moved ({@link SourceFolder}) so that the mod takes its space only once. A moved mod is put
 * together in .moving-mods and goes to mods/ when all of it is there. Its mod.desc leaves the picked folder only after
 * that, so a move that was stopped finds the mod there again and goes on.
 */
final class ModImport {
    interface Progress { void report(String text); }

    private static final Pattern MOUNT = Pattern.compile("(?i)mods/([A-Za-z0-9_.-]+)/");
    private static final int MAX_DEPTH = 3;

    private final ContentResolver resolver;
    private final File game;
    private final Progress progress;
    final List<String> added = new ArrayList<>(), missing = new ArrayList<>(), skipped = new ArrayList<>(),
            leftOut = new ArrayList<>(), homeless = new ArrayList<>(), present = new ArrayList<>(),
            mapless = new ArrayList<>();
    private long copied, total;

    ModImport(ContentResolver resolver, File game, Progress progress) {
        this.resolver = resolver;
        this.game = game;
        this.progress = progress;
    }

    /** The sentence the launcher shows when the import ended. */
    String summary() {
        StringBuilder b = new StringBuilder();
        if (added.isEmpty() && !homeless.isEmpty())
            b.append("These are only more files for ").append(String.join(", ", homeless))
                    .append(", which is not there yet. Add the mod itself first.");
        else if (added.isEmpty() && !present.isEmpty())
            b.append(String.join(", ", present)).append(present.size() == 1 ? " is" : " are").append(" in the app already.");
        else if (added.isEmpty()) b.append("No mod found (a mod is a folder with a mod.desc).");
        else b.append("Added ").append(String.join(", ", added)).append(".");
        if (!missing.isEmpty())
            b.append(" Missing: ").append(String.join(", ", missing))
                    .append(" (folders the mod loads archives from; add them too, from the folder that holds them).");
        if (!skipped.isEmpty()) b.append(" Not replaced: ").append(String.join(", ", skipped)).append(" (the base game).");
        if (!mapless.isEmpty())
            b.append(" ").append(String.join(", ", mapless)).append(mapless.size() == 1 ? " has" : " have")
                    .append(" no maps yet. If they come in a file of their own, add it next.");
        // beside a mod that was added it only confuses
        if (added.isEmpty() && !leftOut.isEmpty()) b.append(" Left out: ").append(String.join(", ", leftOut)).append(" (not a mod to play).");
        return b.toString();
    }

    // ---- a picked folder --------------------------------------------------------------------------------

    private static final String MOVING = ".moving-mods";
    /** One import from a folder at a time: two of them would take each other's files. */
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    /** A file or folder of a mod, and its place in it ("Levels/Map/server.zip"). */
    private static final class Item {
        final SourceFolder.Node node;
        final String path;

        Item(SourceFolder.Node node, String path) {
            this.node = node;
            this.path = path;
        }
    }

    /** A folder that is added to mods/. */
    private static final class Found {
        final String name;
        final List<Item> items = new ArrayList<>();
        Item desc;                                             // its mod.desc, not among the items
        long size;
        /** Some of it is only in the app any more, from a move that was stopped. */
        boolean begun;

        Found(String name) { this.name = name; }
    }

    private SourceFolder source;
    private final List<Found> found = new ArrayList<>();

    /** Looks for the mods in a picked folder; take() then adds them. */
    void look(SourceFolder picked) throws IOException {
        source = picked;
        // every folder to MAX_DEPTH below the picked one; the walk does not enter a mod
        List<SourceFolder.Node> dirs = new ArrayList<>(), mods = new ArrayList<>();
        walk(source.root(), 0, dirs, mods);
        Map<String, SourceFolder.Node> imports = new LinkedHashMap<>(), whole = new LinkedHashMap<>();
        for (SourceFolder.Node m : mods) whole.put(m.name.toLowerCase(Locale.ROOT), m);
        for (SourceFolder.Node m : mods) {
            String lists = childText(m, "clientarchives.con") + "\n" + childText(m, "serverarchives.con");
            for (String dep : mounts(lists, m.name)) {
                if (whole.containsKey(dep) || imports.containsKey(dep) || inMods(dep) != null) continue;
                SourceFolder.Node there = null;
                for (SourceFolder.Node d : dirs) if (d.name.equalsIgnoreCase(dep)) { there = d; break; }
                if (there != null) imports.put(dep, there);
                else if (!missing.contains(dep)) missing.add(dep);
            }
        }
        imports.putAll(whole);                                 // a mod goes after the folders it needs, see take()
        for (SourceFolder.Node n : imports.values()) {
            if (isBaseGame(n.name)) { skipped.add(n.name); continue; }
            Found f = new Found(plain(n.name));
            collect(n, "", f);
            File begun = begun(f.name);
            Map<String, Long> here = new HashMap<>();
            int files = 0;
            for (Item i : f.items) {
                if (i.node.dir) continue;
                files++;
                here.put(i.path.toLowerCase(Locale.ROOT), i.node.size);
            }
            if (f.desc != null) here.put("mod.desc", f.desc.node.size);
            f.begun = begun != null && gone(begun, "", here);
            if (files == 0 && !f.begun) {
                // nothing but the mod.desc: a mod that was moved into the app, or none; an older copy stays
                if (inMods(f.name) != null) present.add(f.name);
                else if (f.desc != null) leftOut.add(f.name);
                else if (!missing.contains(f.name)) missing.add(f.name);
                continue;
            }
            found.add(f);
            total += f.size;
        }
    }

    boolean nothing() { return found.isEmpty(); }

    /** What is still to be taken from the picked folder. */
    long size() { return total; }

    String names() {
        List<String> names = new ArrayList<>();
        for (Found f : found) names.add(f.name);
        return String.join(", ", names);
    }

    int maps() {
        Set<String> maps = new HashSet<>();
        for (Found f : found)
            for (Item i : f.items) {
                String[] parts = i.path.toLowerCase(Locale.ROOT).split("/");
                if (parts.length > 2 && parts[0].equals("levels")) maps.add(f.name + "/" + parts[1]);
            }
        return maps.size();
    }

    /** Whether a move of these mods was stopped: it can only go on as a move. */
    boolean begun() {
        for (Found f : found) if (f.begun) return true;
        return false;
    }

    /** The mods whose move was stopped. */
    static List<String> unfinished(File game) {
        List<String> names = new ArrayList<>();
        File[] kids = new File(game, MOVING).listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory()) names.add(k.getName());
        names.sort(null);
        return names;
    }

    /** Deletes what the moves that were stopped have put in the app. */
    static void giveUp(File game) { deleteTree(new File(game, MOVING)); }

    /** Adds what look() found, by copying it or moving it out of the picked folder. */
    void take(boolean wantMove) throws Exception {
        final boolean move = wantMove || begun();
        if (!BUSY.compareAndSet(false, true)) throw new IOException("mods are being added already");
        try {
            long needed = SourceFolder.MOVE_SPACE + (move ? 0 : total), free = GameFolder.free(game);
            if (needed > free)
                throw new IOException("not enough free storage: " + GameFolder.gb(needed) + " are needed, " + GameFolder.gb(free)
                        + " are free" + (move ? "" : " (Move needs less)"));
            // The folders a mod needs come before it, and its mod.desc is deleted after the mod is in place: at every
            // moment the picked folder either still has the mod to go on with, or all of it is in mods/.
            for (Found f : found) {
                File begun = begun(f.name);
                if (begun != null && !f.begun) deleteTree(begun);        // the picked folder has all of it
                File work = !move ? new File(game, ".adding") : f.begun ? begun : new File(game, MOVING + "/" + f.name);
                if (!move) deleteTree(work);
                boolean gone = f.begun;                                  // from the picked folder, at least partly
                final String what = (move ? "Moving " : "Adding ") + f.name;
                progress.report(what + "...");
                try {
                    if (!work.isDirectory() && !work.mkdirs()) throw new IOException("cannot create " + work);
                    for (Item i : f.items) {
                        File out = new File(work, i.path);
                        if (i.node.dir) {
                            if (!out.isDirectory() && !out.mkdirs()) throw new IOException("cannot create " + out);
                            continue;
                        }
                        if (move && i.node.size >= SourceFolder.PIECE) gone = true;                 // it goes in pieces
                        source.take(i.node, out, move, n -> count(n, what, i.node.name));
                        if (move) gone = true;
                    }
                    if (f.desc != null) {
                        File out = new File(work, f.desc.path);
                        source.take(f.desc.node, out, false, n -> count(n, what, f.desc.node.name));
                        try (FileOutputStream end = new FileOutputStream(out, true)) { end.getFD().sync(); }
                    }
                } catch (Exception e) {
                    if (!gone) deleteTree(work);
                    new File(game, MOVING).delete();
                    throw e;
                }
                place(work, f.name);
                added.add(f.name);
                if (move && f.desc != null) try {
                    source.delete(f.desc.node);
                } catch (Exception e) {
                    // left alone in the picked folder it is not taken for a mod again (look)
                }
            }
        } finally {
            BUSY.set(false);
        }
    }

    /** The place of a move that was stopped, or null. */
    private File begun(String name) { return childDir(new File(game, MOVING), name); }

    /** Whether the app has a file, or the end of one, that the picked folder has no more. */
    private static boolean gone(File dir, String path, Map<String, Long> here) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) {
            String at = path + k.getName().toLowerCase(Locale.ROOT);
            if (k.isDirectory()) {
                if (gone(k, at + "/", here)) return true;
            } else if (!at.endsWith(".part")) {
                Long size = here.get(at.endsWith(".moving") ? at.substring(0, at.length() - 7) : at);
                // a file that was cut from its end has whole pieces left
                if (size == null || size > 0 && size % SourceFolder.PIECE == 0 && size < k.length()) return true;
            }
        }
        return false;
    }

    private void collect(SourceFolder.Node dir, String path, Found f) throws IOException {
        for (SourceFolder.Node k : source.list(dir.id)) {
            if (!k.dir && windowsProgram(k.name)) continue;
            Item i = new Item(k, path + k.name);
            if (path.isEmpty() && !k.dir && k.name.equalsIgnoreCase("mod.desc")) f.desc = i;
            else f.items.add(i);
            if (k.dir) collect(k, i.path + "/", f);
            else f.size += Math.max(0, k.size);
        }
    }

    private void walk(SourceFolder.Node dir, int depth, List<SourceFolder.Node> dirs, List<SourceFolder.Node> mods) throws IOException {
        dirs.add(dir);
        List<SourceFolder.Node> kids = source.list(dir.id);
        for (SourceFolder.Node k : kids)
            if (!k.dir && k.name.equalsIgnoreCase("mod.desc")) {
                mods.add(dir);
                return;
            }
        if (depth >= MAX_DEPTH) return;
        for (SourceFolder.Node k : kids) if (k.dir) walk(k, depth + 1, dirs, mods);
    }

    private String childText(SourceFolder.Node dir, String fileName) throws IOException {
        for (SourceFolder.Node k : source.list(dir.id))
            if (!k.dir && k.name.equalsIgnoreCase(fileName)) {
                try (InputStream in = source.open(k)) {
                    return readSmall(in);
                } catch (Exception e) {
                    return "";
                }
            }
        return "";
    }

    // ---- a .zip or a self-extracting .exe ------------------------------------------------------------------

    interface Archive { InputStream open() throws Exception; }

    /** archiveName: the file's name, for a mod whose files sit at the top of the archive (no folder). */
    void fromArchive(Uri file, String archiveName) throws Exception {
        fromArchive(() -> {
            InputStream raw = resolver.openInputStream(file);
            if (raw == null) throw new Exception("cannot open the file");
            return raw;
        }, archiveName);
    }

    void fromArchive(Archive file, String archiveName) throws Exception {
        File staging = new File(game, ".adding-mods");
        deleteTree(staging);
        if (!staging.mkdirs()) throw new Exception("cannot create " + staging);
        try {
            boolean installer;
            try (InputStream raw = file.open()) {
                installer = NsisInstaller.unpack(raw, new Installer(staging));
            }
            if (!installer) try (InputStream raw = file.open()) {
                BufferedInputStream in = new BufferedInputStream(raw, 1 << 16);
                long start = skipToZip(in);
                if (start < 0)
                    throw new Exception("this file holds no zip archive. An installer that has to run on Windows "
                            + "(no zip and not NSIS): install or unpack it on a PC, then add the mod's folder");
                // names not marked UTF-8 are read byte for byte (Latin-1), so an old archive never stops here
                ZipEnd end = new ZipEnd(in, start);
                ZipInputStream zip = new ZipInputStream(new SequenceInputStream(
                        new ByteArrayInputStream(new byte[] {'P', 'K', 3, 4}), end), StandardCharsets.ISO_8859_1);
                String root = staging.getCanonicalPath() + File.separator;
                ZipEntry e;
                int read = 0;
                while (true) {
                    e = zip.getNextEntry();
                    if (e == null) {
                        // the zip reader also stops quietly where a cut-short file ends between two entries:
                        // only the zip's end record, after its list of entries, shows the file is whole
                        byte[] rest = new byte[1 << 16];
                        while (end.read(rest, 0, rest.length) > 0) { }
                        int listed = end.entries();
                        if (listed < 0)
                            throw new Exception("the file is cut short (it ends after " + read + " of its files). "
                                    + "Copy it to the phone again; nothing was added");
                        if (listed != 0xFFFF && listed != read)
                            throw new Exception("only " + read + " of the " + listed + " files in the zip could be "
                                    + "read; nothing was added");
                        break;
                    }
                    read++;
                    String name = e.getName().replace('\\', '/');
                    File out = new File(staging, name);
                    if (!out.getCanonicalPath().startsWith(root)) continue;              // outside: never written
                    if (e.isDirectory()) {
                        out.mkdirs();
                        continue;
                    }
                    if (windowsProgram(name)) continue;
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new Exception("cannot create " + parent);
                    try (OutputStream os = new FileOutputStream(out)) {
                        copyStream(zip, os, "Unpacking", name);
                    }
                }
            }
            List<File> dirs = new ArrayList<>(), mods = new ArrayList<>();
            if (child(staging, "mod.desc") != null) {
                // the mod's files at the top of the archive: the mod is named after the archive
                String base = archiveName.replaceAll("\\.[A-Za-z0-9]+$", "").replaceAll("[^A-Za-z0-9_.-]", "_");
                File named = new File(staging.getParentFile(), ".adding-mods-" + base);
                deleteTree(named);
                if (!staging.renameTo(named)) throw new Exception("cannot rename " + staging);
                File holder = new File(game, ".adding-mods");
                holder.mkdirs();
                File inside = new File(holder, base.isEmpty() ? "mod" : base);
                if (!named.renameTo(inside)) throw new Exception("cannot move " + named);
            }
            walk(staging, 0, dirs, mods);
            Map<String, File> imports = new LinkedHashMap<>();
            for (File m : mods) imports.put(m.getName().toLowerCase(Locale.ROOT), m);
            for (File m : mods) {
                String lists = fileText(child(m, "clientarchives.con")) + "\n" + fileText(child(m, "serverarchives.con"));
                for (String dep : mounts(lists, m.getName())) {
                    if (imports.containsKey(dep) || inMods(dep) != null) continue;
                    File found = null;
                    for (File d : dirs) if (d.getName().equalsIgnoreCase(dep)) { found = d; break; }
                    if (found != null) imports.put(dep, found);
                    else if (!missing.contains(dep)) missing.add(dep);
                }
            }
            List<File> more = new ArrayList<>();
            for (File d : dirs)
                if (!imports.containsKey(d.getName().toLowerCase(Locale.ROOT)) && d.getParentFile().getName().equalsIgnoreCase("mods"))
                    more.add(d);
            for (File m : imports.values()) {
                if (isBaseGame(m.getName())) { skipped.add(m.getName()); continue; }
                progress.report("Adding " + m.getName() + "...");
                place(m, plain(m.getName()));
                added.add(plain(m.getName()));
            }
            for (File d : more) {
                String name = d.getName();
                if (isBaseGame(name)) { skipped.add(name); continue; }
                File there = inMods(name);
                if (there == null) { homeless.add(name); continue; }
                progress.report("Adding files to " + there.getName() + "...");
                int count = subfolders(childDir(d, "levels")).length;
                merge(d, there);
                if (count > 0) mapless.remove(there.getName());
                added.add((count == 0 ? "files" : count == 1 ? "1 map" : count + " maps") + " for " + there.getName());
            }
        } finally {
            deleteTree(staging);
        }
    }

    /** Moves everything in a folder into another one; a file that is already there is replaced. */
    private static void merge(File from, File to) throws Exception {
        File[] kids = from.listFiles();
        if (kids == null) throw new Exception("cannot read " + from);
        for (File k : kids) {
            File there = k.isDirectory() ? childDir(to, k.getName()) : child(to, k.getName());
            if (k.isDirectory() && there != null) merge(k, there);
            else if (!k.renameTo(there != null ? there : new File(to, k.getName()))) throw new Exception("cannot move " + k.getName() + " to " + to);
        }
    }

    /** Takes an installer's files into the staging folder, without what the phone has no use for. */
    private final class Installer implements NsisInstaller.Target {
        private final File staging;

        Installer(File staging) { this.staging = staging; }

        @Override public void choose(Set<String> paths) {
            // a "mod" that loads no archives is a tool for the PC (some bring a web server for statistics)
            Map<String, String> tools = new LinkedHashMap<>();
            for (String p : paths) {
                String[] parts = p.split("/");
                if (parts.length == 3 && parts[0].equalsIgnoreCase("mods") && parts[2].equalsIgnoreCase("mod.desc"))
                    tools.put(parts[1].toLowerCase(Locale.ROOT), parts[1]);
            }
            for (String p : paths) {
                String[] parts = p.toLowerCase(Locale.ROOT).split("/");
                if (parts.length == 3 && parts[2].equals("clientarchives.con")) tools.remove(parts[1]);
            }
            leftOut.addAll(tools.values());
            for (Iterator<String> i = paths.iterator(); i.hasNext(); ) {
                String p = i.next();
                String[] parts = p.split("/");
                if (windowsProgram(p) || parts.length > 2 && parts[0].equalsIgnoreCase("mods") && tools.containsKey(parts[1].toLowerCase(Locale.ROOT)))
                    i.remove();
            }
        }

        private File place(String path) throws IOException {
            File out = new File(staging, path), parent = out.getParentFile();
            if (!out.getCanonicalPath().startsWith(staging.getCanonicalPath() + File.separator)) throw new IOException("bad file name");
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
            return out;
        }

        @Override public OutputStream create(String path) throws IOException {
            return new Counted(new FileOutputStream(place(path)), "Unpacking", path);
        }

        @Override public void copy(String from, String to) throws IOException {
            byte[] buf = new byte[1 << 16];
            try (InputStream in = new FileInputStream(place(from)); OutputStream out = create(to)) {
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
        }
    }

    /** A file being written, for the progress line. */
    private final class Counted extends FilterOutputStream {
        private final String what, file;

        Counted(OutputStream out, String what, String file) {
            super(out);
            this.what = what;
            this.file = file;
        }

        @Override public void write(byte[] b, int off, int n) throws IOException {
            out.write(b, off, n);
            count(n, what, file);
        }
    }

    private void count(int n, String what, String file) {
        long before = copied;
        copied += n;
        if ((copied >> 23) != (before >> 23))
            progress.report(what + ": " + (copied >> 20) + (total > 0 ? " of " + (total >> 20) : "") + " MB\n" + file);
    }

    /**
     * Reads up to the first zip entry ("PK\3\4"), past an installer program at the front (at most 256 MB), and
     * returns where that entry starts in the file, or -1 without one. The signature counts only when a
     * plausible entry header follows it, since the program's own bytes can hold it too.
     */
    private static long skipToZip(BufferedInputStream in) throws Exception {
        final byte[] sig = {'P', 'K', 3, 4};
        int matched = 0;
        long limit = 256L << 20;
        for (long read = 0; read < limit; read++) {
            int b = in.read();
            if (b < 0) return -1;
            if (b == (sig[matched] & 0xff)) {
                if (++matched < 4) continue;
                matched = 0;
                in.mark(32);
                byte[] h = new byte[26];
                int got = 0, n;
                while (got < h.length && (n = in.read(h, got, h.length - got)) > 0) got += n;
                in.reset();
                if (got == h.length && entryHeader(h)) return read - 3;
            } else {
                matched = b == 'P' ? 1 : 0;
            }
        }
        return -1;
    }

    /**
     * Passes an archive through, keeping its last bytes: a whole zip ends with its end record ("PK\5\6", the
     * number of entries, where its list of entries is and how long, a comment of at most 64 KB), which a file
     * cut short does not have. Zips stored inside the archive (a mod's own .zip files) carry end records too,
     * so a record counts only where its list of entries ends right at it.
     */
    private static final class ZipEnd extends FilterInputStream {
        private final byte[] ring = new byte[65535 + 22];
        private final long zipStart;
        private long count;

        /** zipStart: where the zip starts in the file; this stream starts after its first signature. */
        ZipEnd(InputStream in, long zipStart) {
            super(in);
            this.zipStart = zipStart;
        }

        /** Left open: the reader closes its streams at their end, and the file is closed by its owner. */
        @Override public void close() { }

        @Override public int read() throws IOException {
            int b = in.read();
            if (b >= 0) keep(new byte[] {(byte) b}, 0, 1);
            return b;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) keep(b, off, n);
            return n;
        }

        @Override public long skip(long n) throws IOException {      // read, so that no byte goes unseen
            byte[] buf = new byte[(int) Math.min(n, 8192)];
            long done = 0;
            int got;
            while (done < n && (got = read(buf, 0, (int) Math.min(buf.length, n - done))) > 0) done += got;
            return done;
        }

        @Override public boolean markSupported() { return false; }

        private void keep(byte[] b, int off, int n) {
            for (int i = 0; i < n; ) {
                int at = (int) (count % ring.length), part = Math.min(n - i, ring.length - at);
                System.arraycopy(b, off + i, ring, at, part);
                i += part;
                count += part;
            }
        }

        /** The entry count of the zip's own end record, or -1 when what was read has none. */
        int entries() {
            int length = (int) Math.min(count, ring.length);
            byte[] tail = new byte[length];
            for (int i = 0; i < length; i++) tail[i] = ring[(int) ((count - length + i) % ring.length)];
            for (int i = length - 22; i >= 0; i--) {
                if (tail[i] != 'P' || tail[i + 1] != 'K' || tail[i + 2] != 5 || tail[i + 3] != 6) continue;
                int comment = u16(tail, i + 20), here = u16(tail, i + 10);
                if (i + 22 + comment > length || u16(tail, i + 4) != 0 || u16(tail, i + 6) != 0
                        || u16(tail, i + 8) != here) continue;
                long listEnd = (u16(tail, i + 12) | (long) u16(tail, i + 14) << 16)
                        + (u16(tail, i + 16) | (long) u16(tail, i + 18) << 16);
                long at = zipStart + 4 + count - length + i;              // where this record is in the file
                boolean zip64 = u16(tail, i + 16) == 0xFFFF && u16(tail, i + 18) == 0xFFFF;
                // list offsets count from the file's start, or from the zip's in an installer that left them
                if (zip64 || listEnd == at || listEnd + zipStart == at) return here;
            }
            return -1;
        }

        private static int u16(byte[] b, int at) { return (b[at] & 0xff) | (b[at + 1] & 0xff) << 8; }
    }

    /** A local entry header's fields after the signature: a known version, method and name length. */
    private static boolean entryHeader(byte[] h) {
        int version = (h[0] & 0xff) | (h[1] & 0xff) << 8;
        int method = (h[4] & 0xff) | (h[5] & 0xff) << 8;
        int nameLength = (h[22] & 0xff) | (h[23] & 0xff) << 8;
        return version <= 63 && (method == 0 || method == 8 || method == 9 || method == 12 || method == 14)
                && nameLength > 0 && nameLength <= 1024;
    }

    private static void walk(File dir, int depth, List<File> dirs, List<File> mods) {
        dirs.add(dir);
        if (child(dir, "mod.desc") != null && depth > 0) {
            mods.add(dir);
            return;
        }
        if (depth >= MAX_DEPTH + 1) return;                     // the staging folder is one level above
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory()) walk(k, depth + 1, dirs, mods);
    }

    // ---- shared ------------------------------------------------------------------------------------------

    /** The mod folders an archive list mounts from, other than the mod itself, lower case. */
    private static List<String> mounts(String lists, String self) {
        List<String> out = new ArrayList<>();
        Matcher m = MOUNT.matcher(lists);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            if (!name.equalsIgnoreCase(self) && !out.contains(name)) out.add(name);
        }
        return out;
    }

    private File inMods(String name) {
        File[] mods = new File(game, "mods").listFiles();
        if (mods != null) for (File m : mods) if (m.isDirectory() && m.getName().equalsIgnoreCase(name)) return m;
        return null;
    }

    /** A mod's folder name as the launcher and the engine's +modPath take it. */
    private static String plain(String name) { return name.replaceAll("[^A-Za-z0-9_.-]", "_"); }

    private static boolean isBaseGame(String name) {
        return name.equalsIgnoreCase("bf2142");
    }

    /** Puts a finished copy in place as mods/<name>, the older copy (any case) moved away only then. Maps that only the
     *  older copy has stay: a mod's maps can come from a file of their own, or from the player. */
    private void place(File copy, String name) throws Exception {
        File mods = new File(game, "mods");
        if (!mods.isDirectory() && !mods.mkdirs()) throw new Exception("cannot create " + mods);
        File old = new File(game, ".replaced");
        deleteTree(old);
        File existing = inMods(name);
        if (existing != null && !existing.renameTo(old)) throw new Exception("cannot move the old " + existing);
        File dest = new File(mods, name);
        if (!copy.renameTo(dest)) {
            if (existing != null) old.renameTo(existing);
            throw new Exception("cannot move the copy to " + dest);
        }
        File[] maps = subfolders(childDir(old, "levels"));
        if (maps.length > 0) {
            File levels = childDir(dest, "levels");
            if (levels == null && !(levels = new File(dest, "Levels")).mkdirs()) throw new Exception("cannot create " + levels);
            for (File m : maps)
                if (childDir(levels, m.getName()) == null && !m.renameTo(new File(levels, m.getName())))
                    throw new Exception("cannot keep the map " + m.getName());
        }
        deleteTree(old);
        if (child(dest, "mod.desc") != null && subfolders(childDir(dest, "levels")).length == 0) mapless.add(name);
        new File(game, MOVING).delete();                       // stays while a move that was stopped is in it
    }

    private void copyStream(InputStream in, OutputStream os, String what, String file) throws Exception {
        byte[] buf = new byte[1 << 20];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
            count(n, what, file);
        }
    }

    private static boolean windowsProgram(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".exe") || lower.endsWith(".dll");
    }

    private static File child(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isFile() && k.getName().equalsIgnoreCase(name)) return k;
        return null;
    }

    private static File childDir(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory() && k.getName().equalsIgnoreCase(name)) return k;
        return null;
    }

    private static File[] subfolders(File dir) {
        File[] kids = dir == null ? null : dir.listFiles(File::isDirectory);
        return kids == null ? new File[0] : kids;
    }

    private static String fileText(File f) {
        if (f == null) return "";
        try (InputStream in = new FileInputStream(f)) {
            return readSmall(in);
        } catch (Exception e) {
            return "";
        }
    }

    private static String readSmall(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && out.size() < (1 << 20)) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
