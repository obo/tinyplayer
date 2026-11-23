package com.tinyplayer;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.app.AlertDialog;
import android.media.MediaMetadataRetriever;
import android.text.InputType;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    static final int REQ_TREE = 1, REQ_PERM = 2;
    PlayerService svc;
    TextView title, time, status;
    SeekBar seek;
    Button playPause;
    ListView list;
    ArrayAdapter<String> adapter;
    final Handler h = new Handler(Looper.getMainLooper());
    boolean userSeeking;
    int shownIndex = -2;      // the track that is highlighted and centred in the list
    List<Uri> pendingUris; List<String> pendingNames; int pendingStart;     // playlist waiting for the service to be bound

    final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            svc = ((PlayerService.LocalBinder) b).get();
            if (pendingUris != null) { deliver(); }
            refreshList();
        }
        @Override public void onServiceDisconnected(ComponentName n) { svc = null; }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM);
        bindService(new Intent(this, PlayerService.class), conn, Context.BIND_AUTO_CREATE);
        handleIntent(getIntent());
        h.post(tick);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handleIntent(i); }

    @Override protected void onDestroy() {
        h.removeCallbacks(tick);
        try { unbindService(conn); } catch (Exception ignored) { }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI (built in code: no resources needed)
    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (12 * getResources().getDisplayMetrics().density);
        root.setPadding(p, p, p, p);
        title = new TextView(this); title.setTextSize(18); title.setText("TinyPlayer");
        time = new TextView(this); time.setGravity(Gravity.END);
        status = new TextView(this); status.setTextSize(12);
        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { if (user) time.setText(fmt(v) + " / " + fmt(s.getMax())); }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { userSeeking = false; if (svc != null) svc.seekTo(s.getProgress()); }
        });
        LinearLayout row = new LinearLayout(this);
        Button prev = btn("⏮", v -> { if (svc != null) svc.prev(); });
        playPause = btn("▶", v -> { if (svc != null) svc.toggle(); });
        Button next = btn("⏭", v -> { if (svc != null) svc.next(); });
        Button stop = btn("⏹", v -> { if (svc != null) svc.stopAll(); });
        for (Button x : new Button[]{prev, playPause, next, stop}) row.addView(x, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button folder = btn("Open folder…", v -> openFolder());
        Button recent = btn("Recent", v -> showRecent());
        LinearLayout row2 = new LinearLayout(this);
        row2.addView(folder, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(recent, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        list = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<String>()) {
            @Override public View getView(int pos, View convert, android.view.ViewGroup parent) {
                TextView v = (TextView) super.getView(pos, convert, parent);
                boolean cur = svc != null && pos == svc.index;
                v.setText((cur ? "\u25B6 " : "") + getItem(pos));
                v.setTypeface(null, cur ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                v.setBackgroundColor(cur ? 0xFFBBDEFB : 0x00000000);
                return v;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((a, v, pos, id) -> { if (svc != null) svc.play(pos); });
        list.setOnItemLongClickListener((a, v, pos, id) -> { songMenu(pos); return true; });
        root.addView(title); root.addView(time); root.addView(seek); root.addView(row); root.addView(row2); root.addView(status);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    Button btn(String t, View.OnClickListener l) { Button b = new Button(this); b.setText(t); b.setOnClickListener(l); return b; }

    static String fmt(int ms) { int s = ms / 1000; return String.format(Locale.US, "%d:%02d", s / 60, s % 60); }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (svc != null) {
                title.setText(svc.index >= 0 && svc.index < svc.names.size() ? svc.names.get(svc.index) : "TinyPlayer");
                playPause.setText(svc.isPlaying() ? "⏸" : "▶");
                if (!userSeeking) {
                    seek.setMax(Math.max(1, svc.duration())); seek.setProgress(svc.position());
                    time.setText(fmt(svc.position()) + " / " + fmt(svc.duration()));
                }
                status.setText(svc.error != null ? svc.error : (svc.uris.isEmpty() ? "Open a folder, or choose \"Open with TinyPlayer\" in Total Commander." : (svc.index + 1) + " / " + svc.uris.size()));
                if (adapter.getCount() != svc.names.size()) refreshList();
                if (svc.index != shownIndex) { shownIndex = svc.index; adapter.notifyDataSetChanged(); list.post(centreCurrent); }
            }
            h.postDelayed(this, 500);
        }
    };

    /** scrolls the list so that the current track is in the middle of the screen */
    final Runnable centreCurrent = new Runnable() {
        @Override public void run() {
            if (svc == null || svc.index < 0) return;
            int ih = list.getChildCount() > 0 ? list.getChildAt(0).getHeight() : (int) (48 * getResources().getDisplayMetrics().density);
            list.setSelectionFromTop(svc.index, Math.max(0, list.getHeight() / 2 - ih / 2));
        }
    };

    void refreshList() {
        if (svc == null) return;
        adapter.clear(); adapter.addAll(svc.names); adapter.notifyDataSetChanged(); shownIndex = -2;
    }

    // ---------------------------------------------------------------- incoming files
    void handleIntent(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        List<Uri> u = new ArrayList<>();
        if (Intent.ACTION_VIEW.equals(a)) {
            if (i.getData() != null) u.add(i.getData());
            ClipData cd = i.getClipData();
            if (cd != null) for (int k = 0; k < cd.getItemCount(); k++) { Uri x = cd.getItemAt(k).getUri(); if (x != null && !u.contains(x)) u.add(x); }
        } else if (Intent.ACTION_SEND.equals(a)) {
            Uri x = i.getParcelableExtra(Intent.EXTRA_STREAM); if (x != null) u.add(x);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) u.addAll(l);
        } else return;
        if (u.isEmpty()) return;
        boolean needStorage = false;
        for (Uri x : u) if ("file".equals(x.getScheme())) needStorage = true;
        if (needStorage) askStorage();
        // a playlist file (m3u) is expanded to its entries
        List<Uri> all = new ArrayList<>();
        for (Uri x : u) {
            String n = name(x).toLowerCase(Locale.ROOT);
            if (n.endsWith(".m3u") || n.endsWith(".m3u8")) all.addAll(readM3u(x)); else all.add(x);
        }
        List<String> names = new ArrayList<>();
        for (Uri x : all) names.add(name(x));
        String label = names.isEmpty() ? "?" : names.get(0);
        for (Uri x : u) { String n = name(x); if (n.toLowerCase(Locale.ROOT).endsWith(".m3u") || n.toLowerCase(Locale.ROOT).endsWith(".m3u8")) { label = n; break; } }
        if (all.size() > 1 && !label.toLowerCase(Locale.ROOT).contains(".m3u")) label += " (+" + (all.size() - 1) + " more)";
        for (Uri x : all) { try { getContentResolver().takePersistableUriPermission(x, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { } }
        addRecent(false, label, all, names);
        start(all, names, 0);
    }

    void askStorage() {
        String perm = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{perm}, REQ_PERM);
    }

    List<Uri> readM3u(Uri m) {
        List<Uri> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getContentResolver().openInputStream(m), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("http:") || line.startsWith("https:")) continue;      // no network access
                Uri x = line.startsWith("/") ? Uri.fromFile(new java.io.File(line)) : Uri.parse(line);
                if (x.getScheme() == null) continue;                                       // relative paths cannot be resolved for content:// playlists
                out.add(x);
            }
        } catch (Exception e) { Toast.makeText(this, "Cannot read playlist: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
        return out;
    }

    String name(Uri u) {
        if ("content".equals(u.getScheme())) {
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
            } catch (Exception ignored) { }
        }
        String s = u.getLastPathSegment();
        if (s == null) return u.toString();
        int k = s.lastIndexOf('/');
        return k >= 0 ? s.substring(k + 1) : s;
    }

    // ---------------------------------------------------------------- folder
    void openFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(i, REQ_TREE);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TREE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); }
        catch (Exception e) { try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { } }
        loadFolder(tree, true);
    }

    void loadFolder(Uri tree, boolean record) {
        final List<String[]> found = new ArrayList<>();      // {name, uri}
        listMp3(tree, DocumentsContract.getTreeDocumentId(tree), found);
        Collections.sort(found, new Comparator<String[]>() {
            @Override public int compare(String[] a, String[] b) { return a[0].compareToIgnoreCase(b[0]); }
        });
        if (found.isEmpty()) { Toast.makeText(this, "No mp3 files in this folder (or no access any more: use Open folder)", Toast.LENGTH_LONG).show(); return; }
        List<Uri> uris = new ArrayList<>(); List<String> names = new ArrayList<>();
        for (String[] f : found) { names.add(f[0]); uris.add(Uri.parse(f[1])); }
        if (record) {
            String id = DocumentsContract.getTreeDocumentId(tree), lab = id.substring(id.lastIndexOf(':') + 1);
            if (lab.isEmpty()) lab = id; else if (lab.contains("/")) lab = lab.substring(lab.lastIndexOf('/') + 1) + "  (" + lab + ")";
            JSONObject o = recentEntry(true, lab, java.util.Collections.singletonList(tree), null);
            putRecent(o);
        }
        start(uris, names, 0);
    }

    /** the mp3 files directly in the folder (subfolders are not entered) */
    void listMp3(Uri tree, String docId, List<String[]> out) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor c = getContentResolver().query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1), mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".mp3") || "audio/mpeg".equals(mime))
                    out.add(new String[]{name, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)).toString()});
            }
        } catch (Exception e) { Toast.makeText(this, "Cannot list folder: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }

    // ---------------------------------------------------------------- long press menu: rename, show / edit mp3 tag
    void songMenu(final int pos) {
        if (svc == null || pos < 0 || pos >= svc.uris.size()) return;
        final String[] items = {"Rename file", "Show mp3 tag data", "Edit mp3 tag data"};
        new AlertDialog.Builder(this).setTitle(svc.names.get(pos)).setItems(items, (d, which) -> {
            if (which == 0) renameDialog(pos); else if (which == 1) showTags(pos); else editTags(pos);
        }).show();
    }

    void renameDialog(final int pos) {
        final Uri u = svc.uris.get(pos);
        final String old = svc.names.get(pos);
        final EditText in = new EditText(this);
        in.setText(old); in.setSingleLine(true);
        final int dot = old.lastIndexOf('.');
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Rename file").setView(in).setNegativeButton("Cancel", null)
                .setPositiveButton("Rename", (d, w) -> {
                    String nn = in.getText().toString().trim();
                    if (nn.isEmpty() || nn.equals(old) || nn.contains("/")) { if (nn.contains("/")) toast("The name must not contain /"); return; }
                    int k = old.lastIndexOf('.');
                    if (k > 0 && nn.indexOf('.') < 0) nn += old.substring(k);        // keep the extension when none is typed
                    try {
                        Uri res = null;
                        if ("file".equals(u.getScheme())) {
                            java.io.File f = new java.io.File(u.getPath()), g = new java.io.File(f.getParentFile(), nn);
                            if (g.exists()) { toast("A file with this name exists"); return; }
                            if (f.renameTo(g)) res = Uri.fromFile(g);
                        } else if (DocumentsContract.isDocumentUri(this, u)) {
                            res = DocumentsContract.renameDocument(getContentResolver(), u, nn);
                        }
                        if (res == null) { toast("Cannot rename this file (no write access). Use \"Open folder\" and grant access to the folder."); return; }
                        svc.uris.set(pos, res); svc.names.set(pos, name(res).isEmpty() ? nn : nn);
                        refreshList(); toast("Renamed to " + nn);
                    } catch (SecurityException e) { toast("No write access: open the folder again with \"Open folder\" and allow changes.");
                    } catch (Exception e) { toast("Rename failed: " + e.getMessage()); }
                }).create();
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dlg.show();
        // select the name without the suffix (after show(), otherwise the focus change resets the selection)
        in.requestFocus();
        in.post(() -> in.setSelection(0, dot > 0 ? dot : old.length()));
    }

    byte[] readAll(Uri u) throws Exception {
        try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    void showTags(int pos) {
        Uri u = svc.uris.get(pos);
        String txt;
        try {
            byte[] f = readAll(u);
            txt = Id3.parse(f).describe();
            txt += "\nFile size: " + (f.length / 1024) + " kB";
        } catch (Exception e) { txt = "Cannot read the file: " + e.getMessage(); }
        try {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            r.setDataSource(this, u);
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
            if (dur != null) txt += "\nDuration: " + fmt(Integer.parseInt(dur));
            if (br != null) txt += "\nBitrate: " + (Integer.parseInt(br) / 1000) + " kbit/s";
            r.release();
        } catch (Exception ignored) { }
        TextView tv = new TextView(this); tv.setText(txt); tv.setTextIsSelectable(true);
        int p = (int) (16 * getResources().getDisplayMetrics().density); tv.setPadding(p, p, p, p);
        ScrollView sv = new ScrollView(this); sv.addView(tv);
        new AlertDialog.Builder(this).setTitle(svc.names.get(pos)).setView(sv).setPositiveButton("Close", null).show();
    }

    void editTags(final int pos) {
        final Uri u = svc.uris.get(pos);
        final byte[] file; final Id3 tag;
        try { file = readAll(u); tag = Id3.parse(file); } catch (Exception e) { toast("Cannot read the file: " + e.getMessage()); return; }
        final String[] ids = {"TIT2", "TPE1", "TALB", "TYER", "TRCK", "TCON", "COMM"};
        final String[] labels = {"Title", "Artist", "Album", "Year", "Track (e.g. 3/12)", "Genre", "Comment"};
        final String[] cur = {tag.get("TIT2"), tag.get("TPE1"), tag.get("TALB"), tag.year(), tag.get("TRCK"), tag.get("TCON"), tag.comment()};
        if (!tag.hadTag && tag.v1Title != null) { cur[0] = tag.v1Title; cur[1] = tag.v1Artist; cur[2] = tag.v1Album; cur[3] = tag.v1Year; cur[6] = tag.v1Comment; }
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * getResources().getDisplayMetrics().density); box.setPadding(p, p, p, 0);
        final EditText[] et = new EditText[ids.length];
        for (int i = 0; i < ids.length; i++) {
            TextView l = new TextView(this); l.setText(labels[i]); l.setTextSize(12); box.addView(l);
            et[i] = new EditText(this); et[i].setSingleLine(true); et[i].setText(cur[i] == null ? "" : cur[i]);
            if (ids[i].equals("TYER")) et[i].setInputType(InputType.TYPE_CLASS_NUMBER);
            box.addView(et[i]);
        }
        ScrollView sv = new ScrollView(this); sv.addView(box);
        new AlertDialog.Builder(this).setTitle("Edit mp3 tag").setView(sv).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        for (int i = 0; i < ids.length; i++) tag.set(ids[i], et[i].getText().toString().trim());
                        byte[] out = tag.write(file);
                        Id3 chk = Id3.parse(out);                              // sanity check before touching the file
                        if (!out.equals(null) && chk.audioStart + (file.length - tag.audioStart) != out.length) { toast("Internal check failed, nothing written"); return; }
                        try (java.io.OutputStream os = "file".equals(u.getScheme()) ? new java.io.FileOutputStream(u.getPath())
                                : getContentResolver().openOutputStream(u, "wt")) { os.write(out); }
                        toast("Tag saved");
                    } catch (SecurityException e) { toast("No write access: open the folder again with \"Open folder\" and allow changes.");
                    } catch (Exception e) { toast("Saving failed: " + e.getMessage()); }
                }).show();
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------------------------------------------------------------- Recent: folders and files that were opened (newest first)
    static final int MAX_RECENT = 30;

    JSONObject recentEntry(boolean folder, String label, List<Uri> uris, List<String> names) {
        try {
            JSONObject o = new JSONObject();
            o.put("folder", folder); o.put("label", label);
            JSONArray u = new JSONArray(); for (Uri x : uris) u.put(x.toString()); o.put("uris", u);
            JSONArray n = new JSONArray(); if (names != null) for (String x : names) n.put(x); o.put("names", n);
            return o;
        } catch (Exception e) { return null; }
    }

    void addRecent(boolean folder, String label, List<Uri> uris, List<String> names) { putRecent(recentEntry(folder, label, uris, names)); }

    /** stores the entry at the top of the list; an entry with the same uris is moved instead of duplicated */
    void putRecent(JSONObject o) {
        if (o == null) return;
        try {
            SharedPreferences sp = getSharedPreferences("recent", MODE_PRIVATE);
            JSONArray old = new JSONArray(sp.getString("items", "[]")), now = new JSONArray();
            now.put(o);
            String key = o.getBoolean("folder") + o.getJSONArray("uris").toString();
            for (int i = 0; i < old.length() && now.length() < MAX_RECENT; i++) {
                JSONObject x = old.getJSONObject(i);
                if ((x.getBoolean("folder") + x.getJSONArray("uris").toString()).equals(key)) continue;
                now.put(x);
            }
            sp.edit().putString("items", now.toString()).apply();
        } catch (Exception ignored) { }
    }

    void showRecent() {
        final JSONArray items;
        try { items = new JSONArray(getSharedPreferences("recent", MODE_PRIVATE).getString("items", "[]")); } catch (Exception e) { toast("Cannot read the list"); return; }
        if (items.length() == 0) { toast("Nothing opened yet"); return; }
        final String[] labels = new String[items.length()];
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            labels[i] = (o.optBoolean("folder") ? "\uD83D\uDCC1 " : "\u266A ") + o.optString("label");
        }
        new AlertDialog.Builder(this).setTitle("Recent").setItems(labels, (d, which) -> openRecent(items.optJSONObject(which))).setNegativeButton("Close", null).show();
    }

    void openRecent(JSONObject o) {
        try {
            JSONArray u = o.getJSONArray("uris"), n = o.getJSONArray("names");
            if (o.getBoolean("folder")) {
                loadFolder(Uri.parse(u.getString(0)), true);
            } else {
                List<Uri> uris = new ArrayList<>(); List<String> names = new ArrayList<>();
                for (int i = 0; i < u.length(); i++) { uris.add(Uri.parse(u.getString(i))); names.add(i < n.length() ? n.getString(i) : name(uris.get(i))); }
                if (uris.isEmpty()) return;
                putRecent(o);
                start(uris, names, 0);
            }
        } catch (Exception e) { toast("Cannot open this entry: " + e.getMessage()); }
    }

    // ---------------------------------------------------------------- hand over to the service
    void start(List<Uri> uris, List<String> names, int startAt) {
        pendingUris = uris; pendingNames = names; pendingStart = startAt;
        Intent i = new Intent(this, PlayerService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        if (svc != null) deliver();
    }

    void deliver() {
        svc.setPlaylist(pendingUris, pendingNames, pendingStart);
        pendingUris = null; refreshList();
    }
}
