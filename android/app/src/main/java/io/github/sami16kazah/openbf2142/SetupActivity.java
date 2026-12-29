package io.github.sami16kazah.openbf2142;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The launcher. First start: the game data is not part of the APK; the player picks the folder of their own
 * Battlefield 2142 installer, which {@link GameImport} turns into the game folder, or of an installed game, which
 * {@link GameFolder} moves or copies there. After that: the game (mod), bots, unlocks, graphics, touch controls and
 * online settings, and Play.
 */
public class SetupActivity extends Activity {
    private static final int PICK_FOLDER = 1, PICK_MOD_FOLDER = 2, PICK_MOD_FILE = 3;
    /** From the game when its menu switched mods: start it again at once. */
    static final String EXTRA_PLAY = "play";
    private static final int ACCENT = Color.rgb(63, 167, 200);
    private static final int BACKGROUND = Color.rgb(16, 22, 26);
    private TextView status;
    private Button pick, modsButton, playButton, againButton;
    private File game;
    /** The screen that shows, for an import that outlives the one it was started from. */
    private static SetupActivity front;
    /** What a running import says; null when none runs. */
    private static volatile String importing;

    static File gameDir(Activity a) {
        return new File(a.getExternalFilesDir(null), "game");
    }

    /** The engine's folder (its console tables, symbols/): the working directory of the game. */
    static File engineDir(Activity a) {
        return new File(a.getFilesDir(), "engine");
    }

    /** Python's home: lib/python3.14 holds the standard library. */
    static File pythonHome(Activity a) {
        return new File(a.getFilesDir(), "python");
    }

    /** The build (date and commit, from tools/build_apk.sh): which APK a log came from. */
    static String buildName(Activity a) {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** The game folder is complete: mods/bf2142 with its archives and python/, and no import left half done. */
    static boolean hasGame(File dir) {
        return new File(dir, "mods/bf2142/Objects").isDirectory() && new File(dir, "python").isDirectory()
                && !new File(dir, ".importing").exists();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        front = this;
        game = gameDir(this);
        if (hasGame(game)) launcher();
        else importScreen();
        playIfAsked(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        playIfAsked(intent);
    }

    /** The game is over, or the launcher was opened: a crash of the last game is looked for (CrashSender). */
    @Override
    protected void onResume() {
        super.onResume();
        if (importing == null) CrashSender.check(this, this::logNote);
    }

    @Override
    protected void onDestroy() {
        if (front == this) front = null;
        super.onDestroy();
    }

    /** What became of a crash log, under the build line (or as a message while the launcher is not shown). */
    private TextView logLine;

    private void logNote(String text) {
        if (logLine == null) {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
            return;
        }
        logLine.setText(text);
        logLine.setVisibility(android.view.View.VISIBLE);
    }

    /** The game's process ends right after asking; the new one starts once it is gone. */
    private void playIfAsked(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_PLAY, false) || !hasGame(game)) return;
        intent.removeExtra(EXTRA_PLAY);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> startActivity(new Intent(this, GameActivity.class)), 1500);
    }

    // ---- first start: the import ------------------------------------------------------------------

    private void importScreen() {
        LinearLayout root = column();
        root.setGravity(Gravity.CENTER);
        root.addView(title());
        status = new TextView(this);
        status.setText(importing != null ? importing : "Battlefield 2142 for Android.\n"
                + (new File(game, GameFolder.MARK).exists() ? "The game files in the app are not complete. If a move or copy was "
                + "stopped, choose the same folder again: it goes on.\n\n" : "The game files are not included.\n\n")
                + "Copy your Battlefield 2142 to the phone, then choose its folder below: the installed game (1.51, the "
                + "folder that contains \"mods\" and \"python\"; it is moved or copied into the app, as you choose) or its "
                + "installer (Setup with data1.hdr, and the 1.50 update and 1.51 patch; it is unpacked into the app).");
        status.setTextSize(15);
        status.setTextColor(Color.LTGRAY);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, 32, 0, 32);
        root.addView(status);
        pick = new Button(this);
        pick.setText("Choose Battlefield 2142 folder");
        pick.setEnabled(importing == null);
        pick.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER));
        root.addView(pick);
        show(root);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == PICK_MOD_FOLDER || req == PICK_MOD_FILE) {
            if (modsButton != null) addMods(data.getData(), req == PICK_MOD_FILE);
        } else if (req == PICK_FOLDER && pick != null && importing == null) {
            lookAt(data.getData());
        }
    }

    /** What the picked folder holds: an installed game (the player chooses between Move and Copy), else its installer. */
    private void lookAt(Uri tree) {
        begin("Looking at the folder...");
        final SourceFolder source = SourceFolder.picked(getContentResolver(), tree);
        new Thread(() -> {
            SourceFolder.Node hit = null;
            long bytes = 0;
            try {
                hit = GameFolder.find(source);
                if (hit != null) bytes = GameFolder.size(source, hit);
            } catch (Exception e) {
                hit = null;
            }
            final SourceFolder.Node installed = hit;
            final long size = bytes;
            if (installed == null) {
                runImport(tree);
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    importing = null;
                    return;
                }
                // a move that was stopped left the folder with less than the app needs: only a move can go on
                moveOrCopy("Add the game files", GameFolder.gb(size), move -> addGame(source, installed, move),
                        () -> ended("Nothing was changed. Choose the folder of your Battlefield 2142.", false));
            });
        }).start();
    }

    private void addGame(SourceFolder source, SourceFolder.Node installed, boolean move) {
        final String what = move ? "Moving the game files into the app. Keep this screen open.\n" : "Copying the game files...\n";
        say(what);
        new Thread(() -> {
            String error = null;
            try {
                GameFolder.take(source, installed, game, move, (bytes, file) -> say(what + (bytes >> 20) + " MB\n" + file));
            } catch (Exception e) {
                error = "Stopped: " + (e.getMessage() == null ? e.toString() : e.getMessage())
                        + ".\nChoose the folder again to go on.";
            }
            ended(error, error == null);
        }).start();
    }

    private void begin(String text) {
        importing = text;
        if (pick != null) pick.setEnabled(false);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say(text);
    }

    /** The import is over: the launcher, or what went wrong. */
    private static void ended(String text, boolean ok) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            importing = null;
            SetupActivity a = front;
            if (a == null) return;
            a.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (ok && hasGame(a.game)) {
                a.launcher();
                return;
            }
            if (a.pick != null) a.pick.setEnabled(true);
            if (a.status != null) a.status.setText(text != null ? text : "That folder does not hold all of Battlefield 2142 "
                    + "(mods/bf2142 with its Objects, and python). Choose the folder of your installed game.");
        });
    }

    private static void say(String text) {
        if (importing == null) return;
        importing = text;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            SetupActivity a = front;
            if (a != null && a.status != null && importing != null) a.status.setText(importing);
        });
    }

    private interface MoveChoice { void go(boolean move); }

    private void moveOrCopy(String title, String size, MoveChoice choice, Runnable cancelled) {
        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Size: " + size + ". Free on the phone: " + GameFolder.gb(GameFolder.free(game)) + ".\n\n"
                        + "MOVE needs no extra space: each file is deleted from the folder you chose as soon as it is in the "
                        + "app. This cannot be undone, and the files go with the app if you uninstall it, so keep a copy on your PC. "
                        + "Files the app does not use stay in the folder.\n\n"
                        + "COPY keeps your folder and needs the same space again.")
                .setPositiveButton("Move", (d, which) -> choice.go(true))
                .setNeutralButton("Copy", (d, which) -> choice.go(false))
                .setNegativeButton("Cancel", (d, which) -> d.cancel())
                .setOnCancelListener(d -> cancelled.run())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    private void runImport(Uri tree) {
        GameImport imp = new GameImport(this, tree);
        final File logFile = new File(getExternalFilesDir(null), "import.log");
        String result;
        boolean ok = false;
        File mark = new File(game, GameFolder.MARK);
        try (FileOutputStream logOut = new FileOutputStream(logFile)) {
            GameImport.Listener listener = new GameImport.Listener() {
                long last;
                @Override public void onLine(String line) {
                    try {
                        logOut.write((line + "\n").getBytes("UTF-8"));
                    } catch (Exception ignored) {
                    }
                    say(line);
                }
                @Override public void onProgress(String part, int done, int total, String file) {
                    long now = System.currentTimeMillis();
                    if (now - last < 250) return;
                    last = now;
                    say(label(part) + (total > 0 ? " " + done + " / " + total : "") + "\n" + file);
                }
            };
            if (!game.isDirectory() && !game.mkdirs()) throw new Exception("cannot create " + game);
            mark.mkdirs();
            List<String[]> files = imp.findInstaller(imp.root(), 0, new ArrayList<>());
            if (files.isEmpty()) {
                result = "That folder holds neither the Battlefield 2142 installer (Setup with data1.hdr) nor an "
                        + "installed game (mods and python). Please choose another folder.";
            } else {
                int r = imp.fromInstaller(files, game, Settings.load(this).movies, listener);
                ok = r == GameImport.OK;
                result = r == GameImport.OK ? "Unpacked."
                        : r == GameImport.NO_INSTALLER ? "The installer's Setup folder (data1.hdr, data1.cab, data2.cab) is not complete."
                        : r == GameImport.NO_PATCH ? "The base game is unpacked, but BF2142_Update_1.50.exe or "
                          + "BF2142_Patch_1.51.exe was not in the folder; both are needed for version 1.51."
                        : r == GameImport.WRITE_FAILED ? "Files could not be written (is the phone's storage full? About 2.5 GB are needed)."
                        : "A part of the installer could not be read (an incomplete copy?).";
            }
        } catch (Exception e) {
            result = "Import failed: " + e;
        }
        if (ok) mark.delete();
        ended(result + "\n\nDetails: " + logFile.getAbsolutePath(), ok);
    }

    private static String label(String part) {
        switch (part) {
            case "base": return "Unpacking the game...";
            case "update": return "Unpacking update 1.50...";
            case "patch": return "Unpacking patch 1.51...";
            default: return "Patching to 1.50 (" + part + ")...";
        }
    }

    // ---- the launcher -----------------------------------------------------------------------------

    private void launcher() {
        final Settings settings = Settings.load(this);
        final TouchSettings touch = TouchSettings.load(this);
        LinearLayout root = column();
        root.addView(title());
        TextView build = new TextView(this);
        build.setText("build " + buildName(this));
        build.setTextColor(Color.GRAY);
        build.setGravity(Gravity.CENTER);
        root.addView(build);

        heading(root, "Game");
        final String[][] mods = mods(game);
        String current = mod(game);
        int currentIndex = 0;
        String[] names = new String[mods.length];
        for (int i = 0; i < mods.length; i++) {
            names[i] = mods[i][1];
            if (mods[i][0].equalsIgnoreCase(current)) currentIndex = i;
        }
        final int[] modPick = {currentIndex};
        if (mods.length > 1) choice(root, "Game or mod", names, currentIndex, v -> modPick[0] = v);
        else note(root, "Battlefield 2142 (no mods yet)");
        modsButton = new Button(this);
        modsButton.setText(modsLabel());
        modsButton.setOnClickListener(v -> askMods());
        root.addView(modsButton);
        note(root, "Mods can also be copied over USB into " + new File(game, "mods") + ". An installer that is neither a zip "
                + "nor made with NSIS has to be installed on a PC first, then its folder added.");

        heading(root, "Bots");
        note(root, "Bots fight in Singleplayer and in Multiplayer > Create Game with game mode Co-op, at 16, 32 and 64 "
                + "players; the number below is used for every such game. The retail maps with bot navigation are "
                + "Cerbere Landing, Fall of Berlin, Suez Canal, Verdun and Belgrade, and DICE's bot navigation covers "
                + "only their 16-player area. Many bots slow the phone down.");
        slider(root, "Number of bots (up to 255; a phone keeps up with about 20-40)", 0, 255, settings.bots, v -> settings.bots = v);
        slider(root, "Bot skill (%)", 0, 100, settings.botSkill, v -> settings.botSkill = v);
        choice(root, "Maps at 32 and 64 players", new String[] {
                "Real 32/64 map (bots only at the middle control points, few of them)",
                "16-player bot area with the whole map open (every bot fights)"},
                settings.bigMaps, v -> settings.bigMaps = v);
        final CheckBox unlocks = check(root, "All weapons and unlocks (off: the kits' own weapons; no stats server ranks you up)", settings.allUnlocks);

        heading(root, "Graphics");
        note(root, "The phone's GPU has no DXT textures, so they are unpacked when loaded: Medium (the default) "
                + "loads big textures at half size (a quarter of the memory), Low at a quarter, Very low at an eighth "
                + "with the game's lowest settings and a shorter view. Ultra low also leaves out grass and small far "
                + "things and sees less far, for very old phones. The frame is drawn smaller than the screen and scaled "
                + "up. On a slow phone fewer bots help the most.");
        choice(root, "Graphics", Graphics.shownNames(), Graphics.shownIndex(settings.graphics),
                v -> settings.graphics = Graphics.SHOWN[v]);
        slider(root, "Drawing resolution (% of the screen; 0 = the graphics setting's)", 0, 100, settings.renderScale,
                v -> settings.renderScale = v == 0 ? 0 : Math.max(Graphics.LEAST_SCALE, v));
        int capIndex = 3;
        for (int i = 0; i < Settings.FPS_CAPS.length; i++) if (Settings.FPS_CAPS[i] == settings.fpsCap) capIndex = i;
        choice(root, "Frame rate limit (lower is steadier, cooler and saves battery; 90 and 120 need a screen that fast)",
                Settings.FPS_NAMES, capIndex, v -> settings.fpsCap = Settings.FPS_CAPS[v]);
        final CheckBox showFps = check(root, "Show the frame rate and the battery's temperature in the game", settings.showFps);

        heading(root, "Touch controls");
        note(root, "Only the buttons that work right now are shown and MORE holds every other key. SPOT and ORDERS: "
                + "tap to spot or for the middle entry; hold, slide to an entry of the commo rose and lift to send it. "
                + "In menus a tap is a click and KEYS opens the keyboard for text fields (account and soldier names, IP "
                + "addresses).");
        choice(root, "Touch controls (Auto hides them while a gamepad, mouse or keyboard is used; a touch shows them)",
                new String[] {"Shown", "Auto", "Hidden"}, touch.touchMode, v -> touch.touchMode = v);
        TextView padHelp = new TextView(this);
        padHelp.setTextColor(Color.LTGRAY);
        padHelp.setText("Gamepad: left stick move (click: sprint), right stick look or aim, RT fire, LT aim, A jump, "
                + "B crouch, X reload, Y enter/exit, LB radio (hold, aim, RT to send), RB next weapon, right stick "
                + "click camera, d-pad prone / pick up kit / squad orders / map, Start menu, Select score. A mouse and "
                + "a keyboard work as on a PC.");
        root.addView(padHelp);
        slider(root, "Look speed (%)", 25, 300, touch.look, v -> touch.look = v);
        slider(root, "Look speed while zoomed (% of look speed)", 30, 100, touch.zoomLook, v -> touch.zoomLook = v);
        choice(root, "AIM button", new String[] {"Toggle", "Hold", "Toggle + peek"}, touch.aimMode, v -> touch.aimMode = v);
        choice(root, "Aiming in tanks, walkers, gunner seats, hover vehicles and boats",
                new String[] {"Stick (hold to keep turning)", "Drag"}, touch.vehicleDrag ? 1 : 0, v -> touch.vehicleDrag = v == 1);
        slider(root, "Drag speed in those seats (%)", 25, 400, touch.vehicleDragSpeed, v -> touch.vehicleDragSpeed = v);
        slider(root, "Turret stick speed (%)", 50, 200, touch.turret, v -> touch.turret = v);
        slider(root, "Turret stick up and down speed (% of sideways)", 40, 100, touch.turretVertical, v -> touch.turretVertical = v);
        slider(root, "Flight stick speed, gunships and transports (%)", 25, 300, touch.flight, v -> touch.flight = v);
        final CheckBox heliTilt = check(root, "Gunships and transports: the right stick tilts them and they level "
                + "themselves when let go (off: the stick turns them, like a mouse); the LEVEL button, or H on a keyboard, "
                + "switches it in the game", touch.heliTilt);
        slider(root, "Gunship and transport lean at full stick (degrees)", 5, 35, touch.heliTiltMax, v -> touch.heliTiltMax = v);
        choice(root, "LOOK in gunships and transports", new String[] {"Hold", "Tap: on / off (the middle mouse button too)"},
                touch.lookToggle ? 1 : 0, v -> touch.lookToggle = v == 1);
        choice(root, "WPN tap", new String[] {"Previous weapon", "Next weapon"}, touch.wpnNext ? 1 : 0, v -> touch.wpnNext = v == 1);
        slider(root, "EXIT hold (ms; ejecting and aircraft seats +100)", 0, 800, touch.exitHold, v -> touch.exitHold = v);
        slider(root, "Shortest key press (ms)", 80, 200, touch.minPress, v -> touch.minPress = v);
        slider(root, "Button size (%)", 80, 120, touch.size, v -> touch.size = v);
        slider(root, "Button visibility (%)", 30, 150, touch.opacity, v -> touch.opacity = v);
        final CheckBox crouchToggle = check(root, "CROUCH stays down until pressed again (also DUCK in turrets)", touch.crouchToggle);
        final CheckBox rezoom = check(root, "Zoom back in after a bolt-action shot", touch.rezoom);
        final CheckBox autoReload = check(root, "Reload a gun whose magazine stays empty", touch.autoReload);
        final CheckBox forwardLock = check(root, "Forward lock: lift the left thumb in the stick's top ring for RUN, CRUISE or THR", touch.forwardLock);
        final CheckBox pedalLand = check(root, "Pedals in tanks, walkers, cars, hover vehicles and boats: hold GAS to "
                + "drive and BRAKE to brake or reverse; the stick only steers (no CRUISE lock)", (touch.pedals & 1) != 0);
        final CheckBox pedalJet = check(root, "Pedals in jets: hold THR+ for throttle, AB for afterburner, THR- to slow "
                + "down; the stick is the rudder (no THR lock)", (touch.pedals & 2) != 0);
        final CheckBox pedalHeli = check(root, "Pedals in gunships and transports: hold UP or DOWN to climb or descend; "
                + "the stick only turns", (touch.pedals & 4) != 0);
        final CheckBox leftFire = check(root, "Left FIRE in seats that cannot move (gunners, passengers)", touch.leftFire);
        final CheckBox slideAim = check(root, "Sliding on FIRE and AIM turns the view (off: those buttons only press)", touch.slideAim);
        final CheckBox footFire = check(root, "Left FIRE on foot too: a second button at the upper left for the index finger (EDIT HUD moves it)", touch.footFire);
        boolean hasGyro = ((android.hardware.SensorManager) getSystemService(SENSOR_SERVICE))
                .getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE) != null;
        if (hasGyro) {
            choice(root, "Gyroscope aiming (turn and tilt the phone to aim; on foot and in turrets)",
                    new String[] {"Off", "Always", "Only while zoomed (AIM)", "Only while firing"}, touch.gyro, v -> touch.gyro = v);
            slider(root, "Gyroscope speed (%; 100 turns the view as far as the phone)", 25, 300, touch.gyroSpeed,
                    v -> touch.gyroSpeed = v);
            slider(root, "Gyroscope up and down speed (% of sideways)", 25, 200, touch.gyroVertical, v -> touch.gyroVertical = v);
        } else {
            note(root, "Gyroscope aiming: this phone has no gyroscope.");
        }
        final CheckBox gyroInvert = check(root, "Invert gyroscope up and down", touch.gyroInvertY);
        final CheckBox hints = check(root, "Control hints (stick legends, one-time tips)", touch.hints);
        final CheckBox invertFlight = check(root, "Flight stick: push up for nose up (off: push up for nose down)", touch.invertFlight);
        final CheckBox haptics = check(root, "Vibrate on button press", touch.haptics);
        Button resetLayout = new Button(this);
        resetLayout.setText("Reset EDIT HUD (every moved, resized, hidden or added touch control goes back)");
        resetLayout.setOnClickListener(v -> {
            File layout = new File(getFilesDir(), TouchLayout.FILE);
            boolean had = layout.exists();
            String text = !had ? "The touch layout had no changes." : layout.delete() ? "Touch layout reset." : "Could not reset.";
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        });
        root.addView(resetLayout);

        heading(root, "Multiplayer");
        note(root, "LAN games: Multiplayer in the game's menu; phones and PCs on the same Wi-Fi find each other (UDP "
                + "query port 29900). Players need the same game files and app version.");
        note(root, "Online play logs in to an account of the chosen service on the game's login page: create one "
                + "there with CREATE NEW ACCOUNT (use a password you use nowhere else). NovGames runs BF2142's "
                + "online services today; OpenSpy's stopped answering in December 2026. Off: offline and LAN, signed "
                + "in at once as the local player below.");
        choice(root, "Online play", Settings.ONLINE_NAMES, settings.online, v -> settings.online = v);
        TextView nameLabel = new TextView(this);
        nameLabel.setTextColor(Color.WHITE);
        nameLabel.setText("Local player name (offline and LAN; letters, digits, _ - [ ])");
        root.addView(nameLabel);
        final android.widget.EditText nameField = new android.widget.EditText(this);
        nameField.setText(settings.name);
        nameField.setTextColor(Color.WHITE);
        nameField.setSingleLine(true);
        nameField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        root.addView(nameField);

        heading(root, "Log");
        note(root, "For bug reports: " + new File(getExternalFilesDir(null), "openbf2142.log").getAbsolutePath()
                + " (the run before it is openbf2142.prev.log; a run that crashed or that Android ended also keeps its "
                + "log as openbf2142.crash-<date>.log).");
        if (CrashSender.available()) {
            CheckBox send = check(root, "After a crash or an error, send the log to the developer by itself",
                    CrashSender.choice(this) == CrashSender.ALWAYS);
            send.setOnClickListener(v -> CrashSender.choose(this, send.isChecked() ? CrashSender.ALWAYS : CrashSender.NEVER));
            note(root, CrashSender.WHAT);
        }

        final Button play = new Button(this);
        play.setText("Play");
        play.setOnClickListener(v -> {
            touch.crouchToggle = crouchToggle.isChecked();
            touch.rezoom = rezoom.isChecked();
            touch.autoReload = autoReload.isChecked();
            touch.forwardLock = forwardLock.isChecked();
            touch.pedals = (pedalLand.isChecked() ? 1 : 0) | (pedalJet.isChecked() ? 2 : 0) | (pedalHeli.isChecked() ? 4 : 0);
            touch.leftFire = leftFire.isChecked();
            touch.slideAim = slideAim.isChecked();
            touch.footFire = footFire.isChecked();
            touch.gyroInvertY = gyroInvert.isChecked();
            touch.hints = hints.isChecked();
            touch.haptics = haptics.isChecked();
            touch.invertFlight = invertFlight.isChecked();
            touch.heliTilt = heliTilt.isChecked();
            touch.save(this);
            settings.allUnlocks = unlocks.isChecked();
            settings.showFps = showFps.isChecked();
            String typed = nameField.getText().toString().trim();
            if (!typed.matches("[A-Za-z0-9_\\-\\[\\]]{1,20}")) {
                Toast.makeText(this, "Player name: 1-20 letters, digits, _ - [ ]", Toast.LENGTH_LONG).show();
                return;
            }
            settings.name = typed;
            settings.save(this);
            setMod(game, mods.length > 0 ? mods[Math.max(0, Math.min(mods.length - 1, modPick[0]))][0] : "bf2142");
            if (!hasVulkan(this) && !vulkanWarned) {
                // SDL draws through Vulkan on Android; without a driver the game cannot open its window
                vulkanWarned = true;
                new android.app.AlertDialog.Builder(this)
                        .setTitle("No Vulkan driver reported")
                        .setMessage("OpenBF2142 draws with Vulkan (1.0 or newer) and this phone does not report a "
                                + "Vulkan GPU driver, so the game will probably not start. Press Play again to try anyway.")
                        .setPositiveButton("OK", null)
                        .show();
                return;
            }
            checkFiles(play, mod(game), () -> start(play));
        });
        playButton = play;
        root.addView(play, 2);   // under the title and the build
        String problem = lastRunProblem(new File(getExternalFilesDir(null), "openbf2142.log"));
        if (problem != null) {
            TextView t = new TextView(this);
            t.setText("The last game ended with a problem: " + problem + "\nFor a bug report, attach "
                    + new File(getExternalFilesDir(null), "openbf2142.log").getAbsolutePath());
            t.setTextColor(Color.rgb(255, 170, 120));
            t.setPadding(0, 0, 0, 8);
            root.addView(t, 3);
        }
        logLine = new TextView(this);
        logLine.setTextColor(Color.rgb(160, 210, 160));
        logLine.setPadding(0, 8, 0, 8);
        logLine.setVisibility(android.view.View.GONE);
        root.addView(logLine, 3);

        Button again = new Button(this);
        again.setText("Import the game files again");
        again.setOnClickListener(v -> {
            new File(game, GameFolder.MARK).mkdirs();   // hasGame() is false until a new import completes
            recreate();
        });
        againButton = again;
        root.addView(again);
        show(root);
    }

    /** Unpacks what a new build brings, then starts the game. */
    private void start(Button play) {
        play.setEnabled(false);
        play.setText("Preparing...");
        new Thread(() -> {
            String error = null;
            try {
                prepareRuntime(msg -> runOnUiThread(() -> play.setText(msg)));
            } catch (Exception e) {
                error = e.toString();
            }
            final String err = error;
            runOnUiThread(() -> {
                play.setEnabled(true);
                play.setText("Play");
                if (err != null) Toast.makeText(this, "Could not prepare the game: " + err, Toast.LENGTH_LONG).show();
                else startActivity(new Intent(this, GameActivity.class));
            });
        }).start();
    }

    /**
     * Before a game: tells the player about archives a copy left incomplete (GameFiles), which end the game with an
     * error that says nothing about them. Playing anyway is possible, and the same files are not named again.
     */
    private void checkFiles(Button play, String mod, Runnable start) {
        play.setEnabled(false);
        new Thread(() -> {
            java.util.List<String> found = new java.util.ArrayList<>();
            try {
                found = GameFiles.problems(game, mod);
            } catch (Exception ignored) {
            }
            final String text = android.text.TextUtils.join("\n", found);
            final int count = found.size();
            final String few = android.text.TextUtils.join("\n", found.subList(0, Math.min(8, count)));
            runOnUiThread(() -> {
                play.setEnabled(true);
                if (isFinishing() || isDestroyed()) return;
                android.content.SharedPreferences known = getSharedPreferences("game-files", MODE_PRIVATE);
                if (count == 0 || text.equals(known.getString("known", ""))) {
                    start.run();
                    return;
                }
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Some game files look incomplete")
                        .setMessage(few + (count > 8 ? "\nand " + (count - 8) + " more" : "") + "\n\nThe game or a map may stop "
                                + "with an error. Copy these files from your Battlefield 2142 or mod folder again.")
                        .setPositiveButton("Play anyway", (d, which) -> {
                            known.edit().putString("known", text).apply();
                            start.run();
                        })
                        .setNegativeButton("Back", null)
                        .show();
            });
        }, "game files").start();
    }

    // ---- adding mods (ModImport) ---------------------------------------------------------------------

    private static final String MODS_LABEL = "Add mods (a folder, a .zip or an installer .exe)";

    private void setLauncherEnabled(boolean enabled) {
        for (Button b : new Button[] {playButton, againButton, modsButton}) if (b != null) b.setEnabled(enabled);
    }

    private void askMods() {
        final String unfinished = String.join(", ", ModImport.unfinished(game));
        List<String> ways = new ArrayList<>(java.util.Arrays.asList("A folder (a mod, a folder of mods, an unpacked installer)",
                "A .zip or an installer .exe"));
        if (!unfinished.isEmpty()) ways.add("Give up moving " + unfinished + " (deletes what was moved so far)");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Add mods from")
                .setItems(ways.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_MOD_FOLDER);
                    } else if (which == 1) {
                        Intent pickFile = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pickFile.addCategory(Intent.CATEGORY_OPENABLE);
                        pickFile.setType("*/*");
                        startActivityForResult(pickFile, PICK_MOD_FILE);
                    } else {
                        giveUpMods(unfinished);
                    }
                })
                .show();
    }

    private void giveUpMods(String names) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Delete what was moved of " + names + "?")
                .setMessage("These files are only in the app any more: the folder you chose no longer has them. "
                        + "To add the mod later, copy it to the phone again.")
                .setPositiveButton("Delete", (d, which) -> {
                    setLauncherEnabled(false);
                    modsButton.setText("Deleting...");
                    new Thread(() -> {
                        ModImport.giveUp(game);
                        runOnUiThread(() -> {
                            modsButton.setText(modsLabel());
                            setLauncherEnabled(true);
                        });
                    }).start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private interface ModJob { void run(ModImport mods) throws Exception; }

    private String modsLabel() {
        List<String> unfinished = ModImport.unfinished(game);
        return unfinished.isEmpty() ? MODS_LABEL
                : "Add mods: moving " + String.join(", ", unfinished) + " was stopped. Tap and choose its folder again to go on";
    }

    /** Adds the mods of a picked folder or archive (ModImport). For a folder the player chooses between Move and Copy. */
    private void addMods(Uri picked, boolean archive) {
        final Button button = modsButton;
        setLauncherEnabled(false);
        button.setText("Looking for mods...");
        final ModImport imp = new ModImport(getContentResolver(), game, msg -> runOnUiThread(() -> button.setText(msg)));
        if (archive) {
            runMods(imp, picked, mods -> mods.fromArchive(picked, displayName(picked)));
            return;
        }
        new Thread(() -> {
            String problem = null;
            try {
                imp.look(SourceFolder.picked(getContentResolver(), picked));
                if (imp.nothing()) problem = imp.summary();
            } catch (Exception e) {
                problem = "Stopped: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            final String text = problem;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (text == null) {
                    chooseMods(imp);
                    return;
                }
                button.setText(text + " Tap to try again.");
                setLauncherEnabled(true);
            });
        }).start();
    }

    private void chooseMods(ModImport imp) {
        final Runnable cancelled = () -> {
            setLauncherEnabled(true);
            modsButton.setText(modsLabel());
        };
        if (!imp.begun()) {
            int maps = imp.maps();
            moveOrCopy("Add " + imp.names(), GameFolder.gb(imp.size()) + (maps == 0 ? "" : maps == 1 ? ", 1 map" : ", " + maps + " maps"),
                    move -> runMods(imp, null, mods -> mods.take(move)), cancelled);
            return;
        }
        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Go on moving " + imp.names() + "?")
                .setMessage("This move was stopped before. What was moved so far is in the app and no longer in the folder. "
                        + "Still to move: " + GameFolder.gb(imp.size()) + ".")
                .setPositiveButton("Go on", (d, which) -> runMods(imp, null, mods -> mods.take(true)))
                .setNegativeButton("Cancel", (d, which) -> d.cancel())
                .setOnCancelListener(d -> cancelled.run())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    /** Runs the import and opens the launcher again so the new mods are in its list (their maps get every bot size when
     *  a game starts, prepareRuntime). file: the .zip or installer it is from, which the player can then delete; null for a folder. */
    private void runMods(ModImport imp, Uri file, ModJob job) {
        final Button button = modsButton;
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String result;
            long size = -1;
            try {
                job.run(imp);
                result = imp.summary();
                if (file != null && !imp.added.isEmpty()) size = deletable(file);
            } catch (Exception e) {
                result = "Stopped: " + (e.getMessage() == null ? e.toString() : e.getMessage())
                        + (imp.added.isEmpty() ? "" : " (added " + String.join(", ", imp.added) + ")") + "."
                        + (ModImport.unfinished(game).isEmpty() ? "" : " What was moved is safe in the app: choose the same folder "
                        + "again to go on.");
            }
            final String text = result;
            final boolean reopen = !imp.added.isEmpty();
            final long bytes = size;
            runOnUiThread(() -> {
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (isFinishing() || isDestroyed()) return;
                if (reopen) {
                    modsAdded(text, bytes < 0 ? null : file, bytes);
                } else {
                    button.setText(text + " Tap to try again.");
                    setLauncherEnabled(true);
                }
            });
        }).start();
    }

    /** The result, to be read in full (Android cuts a toast after two lines), and the offer to delete the added file. */
    private void modsAdded(String text, Uri file, long bytes) {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this).setTitle("Add mods");
        text += "\n\nChoose the mod under \"Game or mod\".";
        if (file == null) {
            b.setMessage(text).setPositiveButton("OK", null);
        } else {
            final String name = displayName(file);
            b.setMessage(text + "\n\n" + name + (bytes == 0 ? "" : " (" + GameFolder.gb(bytes) + ")") + " is still on the phone. The game "
                            + "does not need it any more. Delete it? This cannot be undone.")
                    .setPositiveButton("Delete the file", (d, which) -> {
                        boolean gone;
                        try {
                            gone = android.provider.DocumentsContract.deleteDocument(getContentResolver(), file);
                        } catch (Exception e) {
                            gone = false;
                        }
                        Toast.makeText(this, gone ? name + " is deleted." : "Android does not let the app delete it. Use the phone's "
                                + "file app.", Toast.LENGTH_LONG).show();
                    })
                    .setNegativeButton("Keep it", null);
        }
        android.app.AlertDialog dialog = b.setOnDismissListener(d -> recreate()).create();      // the mod list shows the new mods
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    /** The size of a picked file that Android lets the app delete (0: unknown), or -1. */
    private long deletable(Uri file) {
        if (!android.provider.DocumentsContract.isDocumentUri(this, file)) return -1;
        String[] columns = {android.provider.DocumentsContract.Document.COLUMN_FLAGS, android.provider.DocumentsContract.Document.COLUMN_SIZE};
        try (android.database.Cursor c = getContentResolver().query(file, columns, null, null, null)) {
            if (c != null && c.moveToFirst() && (c.getInt(0) & android.provider.DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0)
                return c.isNull(1) ? 0 : Math.max(0, c.getLong(1));
        } catch (Exception ignored) {
        }
        return -1;
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return "mod";
    }


    // ---- the runtime the game needs besides the game data --------------------------------------------

    private interface Progress { void say(String text); }

    /** Unpacks the APK's engine tables (assets/engine) and Python's standard library (assets/python-stdlib.zip)
     *  into the app's files, once per build. */
    /** A crash, a GPU that could not be opened, or a game that stopped drawing, from the last run's log. */
    static String lastRunProblem(File log) {
        if (!log.isFile()) return null;
        String found = null;
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(log, "r")) {
            long from = Math.max(0, f.length() - 64 * 1024);
            f.seek(from);
            byte[] tail = new byte[(int) (f.length() - from)];
            f.readFully(tail);
            for (String line : new String(tail, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.startsWith("[crash] ") || line.contains("SDL_CreateGPUDevice:") || line.contains("SDL_ClaimWindowForGPUDevice:")
                        || line.contains(" pipeline: ")
                        || line.startsWith("[watchdog] no frame")) found = line.trim();
                if (line.startsWith("[watchdog] frames again")) found = null;
            }
        } catch (Exception ignored) {
        }
        return found;
    }

    private boolean vulkanWarned;

    /** Vulkan 1.0.3 or newer in hardware (Android's own feature flag). */
    static boolean hasVulkan(android.content.Context context) {
        return context.getPackageManager().hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x400003);
    }

    /** The SoC, CPU ABI and Vulkan version for the log (bug reports from other phones). */
    static String deviceSummary(android.content.Context context) {
        String soc = android.os.Build.HARDWARE;
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            soc = android.os.Build.SOC_MANUFACTURER + " " + android.os.Build.SOC_MODEL + " (" + android.os.Build.HARDWARE + ")";
        }
        String vulkan = "none";
        for (android.content.pm.FeatureInfo f : context.getPackageManager().getSystemAvailableFeatures()) {
            if (android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION.equals(f.name)) {
                vulkan = (f.version >> 22) + "." + ((f.version >> 12) & 0x3ff) + "." + (f.version & 0xfff);
            }
        }
        return android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + ", SoC " + soc + ", ABI "
                + android.os.Build.SUPPORTED_ABIS[0] + ", Vulkan " + vulkan;
    }

    private void prepareRuntime(Progress progress) throws Exception {
        // singleplayer and co-op at 16, 32 and 64 players in the levels' menus (quick: a few text files)
        MapSizes.apply(game);
        File stamp = new File(getFilesDir(), "runtime.version");
        String version = buildName(this);
        String had = "";
        try (java.io.FileInputStream in = new java.io.FileInputStream(stamp)) {
            had = new String(readAll(in), "UTF-8");
        } catch (Exception ignored) {
        }
        if (had.equals(version) && new File(pythonHome(this), "lib/python3.14/os.py").isFile()) return;
        progress.say("Unpacking the engine...");
        File engine = engineDir(this);
        deleteTree(engine);
        copyAssets("engine", engine);
        progress.say("Unpacking Python...");
        File lib = new File(pythonHome(this), "lib");
        deleteTree(lib);
        lib.mkdirs();
        try (ZipInputStream zip = new ZipInputStream(getAssets().open("python-stdlib.zip"))) {
            byte[] buf = new byte[1 << 16];
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                File out = new File(lib, e.getName());
                if (!out.getCanonicalPath().startsWith(lib.getCanonicalPath())) continue;
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                out.getParentFile().mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    for (int n; (n = zip.read(buf)) > 0; ) os.write(buf, 0, n);
                }
            }
        }
        try (FileOutputStream out = new FileOutputStream(stamp)) {
            out.write(version.getBytes("UTF-8"));
        }
    }

    private void copyAssets(String path, File dest) throws Exception {
        String[] kids = getAssets().list(path);
        if (kids == null || kids.length == 0) {
            dest.getParentFile().mkdirs();
            try (InputStream in = getAssets().open(path); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            return;
        }
        dest.mkdirs();
        for (String k : kids) copyAssets(path + "/" + k, new File(dest, k));
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    // ---- mods ------------------------------------------------------------------------------------

    /** The mod the launcher picked (game folder's .mod), "bf2142" by default. */
    static String mod(File game) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(new File(game, ".mod"))) {
            String m = new String(readAll(in), "ISO-8859-1").trim();
            if (m.matches("[A-Za-z0-9_.-]+") && new File(game, "mods/" + m).isDirectory()) return m;
        } catch (Exception ignored) {
        }
        return "bf2142";
    }

    static void setMod(File game, String mod) {
        try (FileOutputStream out = new FileOutputStream(new File(game, ".mod"))) {
            out.write(mod.getBytes("ISO-8859-1"));
        } catch (Exception ignored) {
        }
    }

    /** Every mod of the game folder (mods/&lt;folder&gt; with a Mod.desc), Battlefield 2142 first: {folder, name}. */
    static String[][] mods(File game) {
        List<String[]> out = new ArrayList<>();
        File[] dirs = new File(game, "mods").listFiles();
        if (dirs == null) dirs = new File[0];
        java.util.Arrays.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File d : dirs) {
            String folder = d.getName();
            if (!d.isDirectory() || !folder.matches("[A-Za-z0-9_.-]+")) continue;
            boolean desc = false;
            File[] files = d.listFiles();
            if (files != null) for (File f : files) if (f.getName().equalsIgnoreCase("mod.desc")) desc = true;
            if (!desc) continue;
            String[] entry = {folder, folder.equalsIgnoreCase("bf2142") ? "Battlefield 2142" : folder.replace('_', ' ')};
            if (folder.equalsIgnoreCase("bf2142")) out.add(0, entry);
            else out.add(entry);
        }
        return out.toArray(new String[0][]);
    }

    // ---- small UI pieces ---------------------------------------------------------------------------

    private LinearLayout column() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(64, 32, 64, 32);
        root.setBackgroundColor(BACKGROUND);
        return root;
    }

    private void show(LinearLayout root) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.addView(root);
        setContentView(scroll);
    }

    private TextView title() {
        TextView title = new TextView(this);
        title.setText("OpenBF2142");
        title.setTextSize(26);
        title.setTextColor(ACCENT);
        title.setGravity(Gravity.CENTER);
        return title;
    }

    private void heading(LinearLayout root, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(ACCENT);
        t.setTextSize(17);
        t.setPadding(0, 28, 0, 4);
        root.addView(t);
    }

    private void note(LinearLayout root, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.LTGRAY);
        t.setPadding(0, 0, 0, 8);
        root.addView(t);
    }

    private interface IntSink { void set(int value); }

    private void slider(LinearLayout root, final String name, final int min, int max, int value, final IntSink sink) {
        final TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        value = Math.max(min, Math.min(max, value));
        label.setText(name + ": " + value);
        root.addView(label);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                sink.set(p + min);
                label.setText(name + ": " + (p + min));
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        root.addView(bar);
    }

    private int choiceIds = 1000;

    private void choice(LinearLayout root, String name, String[] options, int value, final IntSink sink) {
        TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setText(name);
        root.addView(label);
        RadioGroup group = new RadioGroup(this);
        boolean longLabels = false;
        for (String o : options) if (o.length() > 30) longLabels = true;
        group.setOrientation(options.length > 3 || longLabels ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        final int base = choiceIds;
        choiceIds += 100;
        for (int i = 0; i < options.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(base + i);
            r.setText(options[i]);
            r.setTextColor(Color.WHITE);
            group.addView(r);
        }
        group.check(base + Math.max(0, Math.min(options.length - 1, value)));
        group.setOnCheckedChangeListener((g, id) -> sink.set(id - base));
        root.addView(group);
    }

    private CheckBox check(LinearLayout root, String text, boolean checked) {
        CheckBox box = new CheckBox(this);
        box.setText(text);
        box.setTextColor(Color.WHITE);
        box.setChecked(checked);
        root.addView(box);
        return box;
    }
}
