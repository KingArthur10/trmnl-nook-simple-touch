package com.bpmct.trmnl_nook_simple_touch.lynette;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.bpmct.trmnl_nook_simple_touch.DisplayActivity;

/**
 * Lynette's settings: server, token, home-screen mode. Portrait and unrotated, so the keyboard is upright.
 *
 * Provisioning without typing: put "server=http://host:8099" and "token=..." lines in
 * /media/lynette.txt and start this activity with the extra import=true (device/provision.sh does both).
 * The file is deleted once read, so the token doesn't sit on the USB-visible storage.
 */
public class LynetteSettingsActivity extends Activity {
    static final String IMPORT_FILE = "/media/lynette.txt";
    private final Handler handler = new Handler();
    private EditText server, token;
    private CheckBox home, keepWifi, screensaver;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(24, 20, 24, 20);
        col.setBackgroundColor(Color.WHITE);

        col.addView(label("Lynette", 28, true));
        col.addView(label("Shows the screens your Lynette server renders from Home Assistant.", 16, false));
        col.addView(label("Server (e.g. http://10.0.0.5:8099)", 16, true));
        server = new EditText(this);
        server.setSingleLine(true);
        server.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        server.setText(LynettePrefs.server(this));
        col.addView(server);
        col.addView(label("Device token (from the Lynette panel: Nook → Add device)", 16, true));
        token = new EditText(this);
        token.setSingleLine(true);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setText(LynettePrefs.token(this));
        col.addView(token);

        home = new CheckBox(this);
        home.setText("Use Lynette as the home screen (the n button returns here)");
        home.setTextColor(Color.BLACK);
        home.setChecked(LynettePrefs.isHome(this));
        col.addView(home);
        screensaver = new CheckBox(this);
        screensaver.setText("Use the dashboard as the NOOK screensaver (what shows while asleep)");
        screensaver.setTextColor(Color.BLACK);
        screensaver.setChecked(LynettePrefs.manageScreensaver(this));
        col.addView(screensaver);
        keepWifi = new CheckBox(this);
        keepWifi.setText("Keep Wi-Fi on between updates (for debugging; uses much more battery)");
        keepWifi.setTextColor(Color.BLACK);
        keepWifi.setChecked(LynettePrefs.keepWifiOn(this));
        col.addView(keepWifi);

        col.addView(button("Save and update now", new View.OnClickListener() {
            public void onClick(View v) { save(); }
        }));
        col.addView(button("Import from " + IMPORT_FILE, new View.OnClickListener() {
            public void onClick(View v) { importFile(); }
        }));
        col.addView(button("Open the TRMNL app instead", new View.OnClickListener() {
            public void onClick(View v) {
                LynettePrefs.setHome(LynetteSettingsActivity.this, false);
                startActivity(new Intent(LynetteSettingsActivity.this, DisplayActivity.class));
                finish();
            }
        }));
        col.addView(button("Back", new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        }));
        status = label("", 16, false);
        col.addView(status);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.WHITE);
        sv.addView(col);
        setContentView(sv);

        if (getIntent().getBooleanExtra("import", false)) importFile();
    }

    private TextView label(String text, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, 12, 0, 4);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private void save() {
        String s = server.getText().toString().trim();
        String t = token.getText().toString().trim();
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            status.setText("The server address starts with http://");
            return;
        }
        if (t.length() < 16) {
            status.setText("That token looks too short.");
            return;
        }
        LynettePrefs.setCredentials(this, s, t);
        LynettePrefs.setKeepWifiOn(this, keepWifi.isChecked());
        LynettePrefs.setManageScreensaver(this, screensaver.isChecked());
        boolean wasHome = LynettePrefs.isHome(this);
        LynettePrefs.setHome(this, home.isChecked());
        if (home.isChecked() && !wasHome) {
            status.setText("Saved. Press n, pick Lynette and tick \"Use by default\".");
        } else {
            status.setText("Saved.");
        }
        handler.postDelayed(new Runnable() {
            public void run() {
                Intent i = new Intent(LynetteSettingsActivity.this, LynetteActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                i.putExtra(LynetteActivity.EXTRA_REASON, LynetteActivity.REASON_SETUP);
                startActivity(i);
                finish();
            }
        }, 1500);
    }

    private void importFile() {
        File f = new File(IMPORT_FILE);
        if (!f.exists()) {
            status.setText(IMPORT_FILE + " isn't there.");
            return;
        }
        String s = null, t = null;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(f), 1024);
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("server=")) s = line.substring(7).trim();
                else if (line.startsWith("token=")) t = line.substring(6).trim();
                else if (line.startsWith("home=")) home.setChecked("1".equals(line.substring(5).trim()));
            }
        } catch (Exception e) {
            status.setText("Couldn't read it: " + e.getMessage());
            return;
        } finally {
            if (r != null) try { r.close(); } catch (Exception e) { /* ignore */ }
            f.delete();
        }
        if (s != null) server.setText(s);
        if (t != null) token.setText(t);
        status.setText("Imported (and deleted the file).");
        save();
    }
}
