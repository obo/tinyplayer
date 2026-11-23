package com.tinyplayer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal ID3v2 reader/writer (reads v2.2/2.3/2.4, writes v2.3). Unknown frames are kept, so cover art etc. survive an edit. */
final class Id3 {
    static final class Frame { String id; byte[] data; Frame(String i, byte[] d) { id = i; data = d; } }

    final List<Frame> frames = new ArrayList<>();
    int audioStart;          // offset of the first byte after the ID3v2 tag (0 when there is no tag)
    boolean hadTag;
    String v1Title, v1Artist, v1Album, v1Year, v1Comment;     // ID3v1 fallback (only for display)

    private static final Charset L1 = Charset.forName("ISO-8859-1"), U16 = Charset.forName("UTF-16"), U16LE = Charset.forName("UTF-16LE"),
            U16BE = Charset.forName("UTF-16BE"), U8 = Charset.forName("UTF-8");

    static int syncsafe(byte[] b, int o) { return (b[o] & 0x7F) << 21 | (b[o + 1] & 0x7F) << 14 | (b[o + 2] & 0x7F) << 7 | (b[o + 3] & 0x7F); }
    static int be32(byte[] b, int o) { return (b[o] & 0xFF) << 24 | (b[o + 1] & 0xFF) << 16 | (b[o + 2] & 0xFF) << 8 | (b[o + 3] & 0xFF); }

    static final String[][] V22 = {{"TT2", "TIT2"}, {"TP1", "TPE1"}, {"TAL", "TALB"}, {"TYE", "TYER"}, {"TRK", "TRCK"}, {"TCO", "TCON"},
            {"COM", "COMM"}, {"TP2", "TPE2"}, {"TCM", "TCOM"}, {"TPA", "TPOS"}, {"TEN", "TENC"}, {"TLE", "TLEN"}, {"TCR", "TCOP"}};

    static Id3 parse(byte[] f) {
        Id3 t = new Id3();
        if (f.length >= 128 && f[f.length - 128] == 'T' && f[f.length - 127] == 'A' && f[f.length - 126] == 'G') {
            int o = f.length - 128;
            t.v1Title = str(f, o + 3, 30); t.v1Artist = str(f, o + 33, 30); t.v1Album = str(f, o + 63, 30); t.v1Year = str(f, o + 93, 4); t.v1Comment = str(f, o + 97, 28);
        }
        if (f.length < 10 || f[0] != 'I' || f[1] != 'D' || f[2] != '3') return t;
        int ver = f[3] & 0xFF, flags = f[5] & 0xFF, size = syncsafe(f, 6);
        t.hadTag = true;
        int end = Math.min(f.length, 10 + size);
        t.audioStart = end + ((ver == 4 && (flags & 0x10) != 0) ? 10 : 0);
        byte[] body = Arrays.copyOfRange(f, 10, end);
        if (ver == 3 && (flags & 0x80) != 0) body = unsync(body);
        int p = 0;
        if ((flags & 0x40) != 0 && body.length >= 4) p = ver == 4 ? syncsafe(body, 0) : be32(body, 0) + 4;      // extended header
        int idLen = ver == 2 ? 3 : 4, hdr = ver == 2 ? 6 : 10;
        while (p + hdr <= body.length) {
            if (body[p] == 0) break;                                                                           // padding
            String id = new String(body, p, idLen, L1);
            int sz = ver == 2 ? ((body[p + 3] & 0xFF) << 16 | (body[p + 4] & 0xFF) << 8 | (body[p + 5] & 0xFF)) : ver == 4 ? syncsafe(body, p + 4) : be32(body, p + 4);
            int fl = ver == 2 ? 0 : ((body[p + 8] & 0xFF) << 8 | (body[p + 9] & 0xFF));
            p += hdr;
            if (sz < 0 || p + sz > body.length) break;
            byte[] d = Arrays.copyOfRange(body, p, p + sz);
            p += sz;
            if (ver == 2) {
                String m = null;
                for (String[] x : V22) if (x[0].equals(id)) m = x[1];
                if (id.equals("PIC")) { d = pic2apic(d); m = "APIC"; }
                if (m == null || d == null) continue;
                id = m;
            } else if (ver == 4) {
                if ((fl & 0x000C) != 0) continue;                                                                    // compressed / encrypted: dropped
                if ((fl & 0x0002) != 0) d = unsync(d);                                                              // frame-level unsynchronisation
                if ((fl & 0x0001) != 0 && d.length > 4) d = Arrays.copyOfRange(d, 4, d.length);                      // data length indicator
            } else if ((fl & 0x00C0) != 0) continue;                                                                // v2.3 compressed / encrypted
            t.frames.add(new Frame(id, d));
        }
        return t;
    }

    static byte[] unsync(byte[] b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(b.length);
        for (int i = 0; i < b.length; i++) { o.write(b[i]); if (b[i] == (byte) 0xFF && i + 1 < b.length && b[i + 1] == 0) i++; }
        return o.toByteArray();
    }

    static byte[] pic2apic(byte[] d) {
        if (d.length < 6) return null;
        String fmt = new String(d, 1, 3, L1).toUpperCase();
        String mime = fmt.equals("PNG") ? "image/png" : "image/jpeg";
        int enc = d[0] & 0xFF, type = d[4] & 0xFF, q = 5, step = (enc == 1 || enc == 2) ? 2 : 1;
        while (q + step <= d.length && !(d[q] == 0 && (step == 1 || d[q + 1] == 0))) q += step;
        int dataStart = Math.min(d.length, q + step);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(enc); o.write(mime.getBytes(L1), 0, mime.length()); o.write(0); o.write(type);
        o.write(d, 5, Math.max(0, q - 5)); o.write(0); if (step == 2) o.write(0);
        o.write(d, dataStart, d.length - dataStart);
        return o.toByteArray();
    }

    static String str(byte[] b, int o, int n) {
        int e = o; while (e < o + n && b[e] != 0) e++;
        return new String(b, o, e - o, L1).trim();
    }

    /** the text of a text frame (T***) */
    static String text(byte[] d) {
        if (d.length < 1) return "";
        String s = decode(d[0] & 0xFF, d, 1, d.length - 1);
        int z = s.indexOf('\0');
        return (z >= 0 ? s.substring(0, z) : s).trim();
    }

    static String decode(int enc, byte[] d, int o, int n) {
        if (n <= 0) return "";
        switch (enc) {
            case 1: return new String(d, o, n, U16);
            case 2: return new String(d, o, n, U16BE);
            case 3: return new String(d, o, n, U8);
            default: return new String(d, o, n, L1);
        }
    }

    /** comment frame COMM: encoding, language(3), short description, text -> {description, text} */
    static String[] comment(byte[] d) {
        if (d.length < 5) return new String[]{"", ""};
        int enc = d[0] & 0xFF, p = 4, step = (enc == 1 || enc == 2) ? 2 : 1;
        int q = p;
        while (q + step <= d.length && !(d[q] == 0 && (step == 1 || d[q + 1] == 0))) q += step;
        String desc = decode(enc, d, p, q - p);
        int ts = Math.min(d.length, q + step);
        return new String[]{desc.trim(), decode(enc, d, ts, d.length - ts).trim()};
    }

    String get(String id) {
        for (Frame f : frames) if (f.id.equals(id)) return text(f.data);
        return null;
    }

    String comment() {
        for (Frame f : frames) if (f.id.equals("COMM")) { String[] c = comment(f.data); if (c[0].isEmpty()) return c[1]; }
        for (Frame f : frames) if (f.id.equals("COMM")) return comment(f.data)[1];
        return null;
    }

    String year() { String y = get("TYER"); if (y == null || y.isEmpty()) { y = get("TDRC"); if (y != null && y.length() > 4) y = y.substring(0, 4); } return y; }

    static byte[] textFrameData(String s) {
        boolean latin = true;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 0xFF) latin = false;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (latin) { o.write(0); byte[] b = s.getBytes(L1); o.write(b, 0, b.length); }
        else { o.write(1); o.write(0xFF); o.write(0xFE); byte[] b = s.getBytes(U16LE); o.write(b, 0, b.length); }
        return o.toByteArray();
    }

    static byte[] commentData(String s) {
        boolean latin = true;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 0xFF) latin = false;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(latin ? 0 : 1); o.write('e'); o.write('n'); o.write('g');
        if (latin) { o.write(0); byte[] b = s.getBytes(L1); o.write(b, 0, b.length); }
        else { o.write(0xFF); o.write(0xFE); o.write(0); o.write(0); o.write(0xFF); o.write(0xFE); byte[] b = s.getBytes(U16LE); o.write(b, 0, b.length); }
        return o.toByteArray();
    }

    /** sets (or, for an empty value, removes) one text frame; id "COMM" sets the main comment */
    void set(String id, String value) {
        if (id.equals("TYER")) { for (int i = frames.size() - 1; i >= 0; i--) if (frames.get(i).id.equals("TDRC") || frames.get(i).id.equals("TDAT")) frames.remove(i); }
        if (id.equals("COMM")) {
            int at = -1;
            for (int i = 0; i < frames.size(); i++) if (frames.get(i).id.equals("COMM") && comment(frames.get(i).data)[0].isEmpty()) { at = i; break; }
            if (at < 0) for (int i = 0; i < frames.size(); i++) if (frames.get(i).id.equals("COMM")) { at = i; break; }
            if (value.isEmpty()) { if (at >= 0) frames.remove(at); return; }
            if (at >= 0) frames.set(at, new Frame("COMM", commentData(value))); else frames.add(new Frame("COMM", commentData(value)));
            return;
        }
        int at = -1;
        for (int i = 0; i < frames.size(); i++) if (frames.get(i).id.equals(id)) { at = i; break; }
        if (value.isEmpty()) { if (at >= 0) frames.remove(at); return; }
        Frame nf = new Frame(id, textFrameData(value));
        if (at >= 0) frames.set(at, nf); else frames.add(nf);
    }

    /** the whole file with a new ID3v2.3 tag (the audio data after the old tag is copied unchanged, an ID3v1 tag at the end stays) */
    byte[] write(byte[] file) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Frame f : frames) {
            if (f.id.length() != 4) continue;
            byte[] id = f.id.getBytes(L1);
            body.write(id, 0, 4);
            body.write(f.data.length >>> 24); body.write(f.data.length >>> 16); body.write(f.data.length >>> 8); body.write(f.data.length);
            body.write(0); body.write(0);
            body.write(f.data, 0, f.data.length);
        }
        int pad = 512;
        byte[] padding = new byte[pad];
        body.write(padding, 0, pad);
        int size = body.size();
        ByteArrayOutputStream o = new ByteArrayOutputStream(file.length + size + 16);
        o.write('I'); o.write('D'); o.write('3'); o.write(3); o.write(0); o.write(0);
        o.write((size >> 21) & 0x7F); o.write((size >> 14) & 0x7F); o.write((size >> 7) & 0x7F); o.write(size & 0x7F);
        byte[] b = body.toByteArray();
        o.write(b, 0, b.length);
        o.write(file, audioStart, file.length - audioStart);
        return o.toByteArray();
    }

    /** readable list of all frames for the "show" dialog */
    String describe() {
        StringBuilder sb = new StringBuilder();
        Map<String, String> names = new LinkedHashMap<>();
        names.put("TIT2", "Title"); names.put("TPE1", "Artist"); names.put("TALB", "Album"); names.put("TPE2", "Album artist"); names.put("TRCK", "Track");
        names.put("TPOS", "Disc"); names.put("TYER", "Year"); names.put("TDRC", "Date"); names.put("TCON", "Genre"); names.put("TCOM", "Composer");
        List<String> shown = new ArrayList<>();
        for (Map.Entry<String, String> e : names.entrySet()) { String v = get(e.getKey()); if (v != null && !v.isEmpty()) { sb.append(e.getValue()).append(": ").append(v).append('\n'); shown.add(e.getKey()); } }
        String c = comment(); if (c != null && !c.isEmpty()) sb.append("Comment: ").append(c).append('\n');
        for (Frame f : frames) {
            if (shown.contains(f.id) || f.id.equals("COMM")) continue;
            if (f.id.startsWith("T") && !f.id.equals("TXXX")) sb.append(f.id).append(": ").append(text(f.data)).append('\n');
            else sb.append(f.id).append(": (").append(f.data.length).append(" bytes)\n");
        }
        if (!hadTag && (v1Title != null)) {
            sb.append("ID3v1 tag:\nTitle: ").append(v1Title).append("\nArtist: ").append(v1Artist).append("\nAlbum: ").append(v1Album).append("\nYear: ").append(v1Year).append("\nComment: ").append(v1Comment).append('\n');
        }
        return sb.length() == 0 ? "(no tag data)" : sb.toString();
    }
}
