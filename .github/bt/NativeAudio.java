package com.foxysoxy.bravetube;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Holt eine direkte Audio-Adresse eines Videos, damit die App den Ton selbst abspielen kann (Hintergrund / gesperrter Bildschirm). */
final class NativeAudio {
    private NativeAudio() {}

    static final class Result {
        final List<String> urls = new ArrayList<>();
        String ua = "";
        String error = "";
    }

    static final String[][] CLIENTS = {
            // name, version, id, user agent, extra JSON für den Client
            // Reihenfolge nach Diagnose 4: ANDROID, IOS und VISIONOS liefern die ganze Datei, ANDROID_VR wird nach ca. 1 Minute gesperrt (403)
            {"ANDROID", "20.10.38", "3",
                    "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip",
                    "{\"osName\":\"Android\",\"osVersion\":\"11\"}"},
            {"IOS", "20.10.4", "5",
                    "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    "{\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\",\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\"}"},
            {"VISIONOS", "0.1", "101",
                    "com.google.ios.youtube/0.1 (RealityDevice14,1; U; CPU iOS 18_3_2 like Mac OS X;)",
                    "{\"deviceMake\":\"Apple\",\"deviceModel\":\"RealityDevice14,1\",\"osName\":\"visionOS\",\"osVersion\":\"1.3.21O771\"}"},
            {"ANDROID_VR", "1.65.10", "28",
                    "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    "{\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\",\"androidSdkVersion\":32,\"osName\":\"Android\",\"osVersion\":\"12L\"}"},
            {"ANDROID", "19.44.38", "3",
                    "com.google.android.youtube/19.44.38 (Linux; U; Android 11) gzip",
                    "{\"androidSdkVersion\":30,\"osName\":\"Android\",\"osVersion\":\"11\"}"},
            {"ANDROID_VR", "1.60.19", "28",
                    "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    "{\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\",\"androidSdkVersion\":32,\"osName\":\"Android\",\"osVersion\":\"12L\"}"},
    };

    static String farDetail(String url, String ua, long len) {
        if (url == null || url.isEmpty()) return "keine Adresse";
        if (len <= 0) {
            try { len = Long.parseLong(android.net.Uri.parse(url).getQueryParameter("clen")); } catch (Exception e) { len = 8000000L; }
        }
        StringBuilder sb = new StringBuilder();
        for (int p : new int[]{5, 30, 60, 95}) {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                h.setRequestProperty("User-Agent", ua);
                long off = len * p / 100;
                h.setRequestProperty("Range", "bytes=" + off + "-" + (off + 1023));
                sb.append(p).append("%=").append(h.getResponseCode()).append(" ");
                h.disconnect();
            } catch (Exception e) { sb.append(p).append("%=Fehler "); }
        }
        return sb.toString().trim();
    }

    /** Prüft an drei Stellen (30, 60, 95 %), ob die Datei auch weit hinten abrufbar ist (YouTube sperrt sonst mit 403). Bei Netzfehlern: im Zweifel ja. */
    static boolean opensFar(String url, String ua, long len) {
        if (url == null || url.isEmpty()) return true;
        if (len <= 0) {
            try { len = Long.parseLong(android.net.Uri.parse(url).getQueryParameter("clen")); } catch (Exception e) { len = 8000000L; }
        }
        int[] pc = {30, 60, 95};
        for (int p : pc) {
            long off = len * p / 100;
            HttpURLConnection h = null;
            try {
                h = (HttpURLConnection) new URL(url).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                h.setRequestProperty("User-Agent", ua);
                h.setRequestProperty("Range", "bytes=" + off + "-" + (off + 1023));
                int code = h.getResponseCode();
                if (code == 403 || code == 410) return false;
            } catch (Exception e) {
                // Netzfehler: nicht als Sperre werten
            } finally {
                try { if (h != null) h.disconnect(); } catch (Exception ignored) { }
            }
        }
        return true;
    }

    /** User-Agent des Clients, der die zuletzt gelieferte Stream-Adresse ausgestellt hat (für den Proxy im WebView). */
    static volatile String streamUa = "";

    /** Video mit Ton in einer Datei (ohne Werbung), für den eigenen Player der Seite. */
    /** Testweg: HLS-Angebot (alle Sprachen/Qualitäten) über den iOS-Zugang, nur zum Anzeigen. */
    static org.json.JSONObject hlsInfo(String videoId) {
        org.json.JSONObject h = new org.json.JSONObject();
        try {
            if (videoId == null || !videoId.matches("^[A-Za-z0-9_-]{11}$")) { h.put("error", "Ungültiges Video"); return h; }
            String[] c = CLIENTS[1];
            String raw = post(videoId, c);
            JSONObject sd = new JSONObject(raw).optJSONObject("streamingData");
            String m = sd == null ? "" : sd.optString("hlsManifestUrl", "");
            if (m.isEmpty()) { h.put("error", "iOS-Zugang liefert kein HLS (" + status(raw) + ")"); return h; }
            HttpURLConnection u = (HttpURLConnection) new URL(m).openConnection();
            u.setConnectTimeout(12000);
            u.setReadTimeout(15000);
            u.setRequestProperty("User-Agent", c[3]);
            int code = u.getResponseCode();
            if (code >= 400) { h.put("error", "HLS-Liste HTTP " + code); return h; }
            String txt = YtFetcher.readAll(u.getInputStream());
            JSONArray au = new JSONArray();
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            java.util.TreeSet<Integer> res = new java.util.TreeSet<>();
            for (String line : txt.split("\n")) {
                if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO")) {
                    java.util.regex.Matcher ml = java.util.regex.Pattern.compile("LANGUAGE=\"([^\"]*)\"").matcher(line);
                    java.util.regex.Matcher mn = java.util.regex.Pattern.compile("NAME=\"([^\"]*)\"").matcher(line);
                    String l = ml.find() ? ml.group(1) : "";
                    String n = mn.find() ? mn.group(1) : "";
                    if (seen.add(l + "|" + n)) {
                        JSONObject a = new JSONObject();
                        a.put("l", l);
                        a.put("n", n);
                        a.put("d", line.contains("DEFAULT=YES"));
                        au.put(a);
                    }
                } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    java.util.regex.Matcher mr = java.util.regex.Pattern.compile("RESOLUTION=\\d+x(\\d+)").matcher(line);
                    if (mr.find()) res.add(Integer.parseInt(mr.group(1)));
                }
            }
            JSONArray ra = new JSONArray();
            for (Integer r : res) ra.put(r);
            h.put("ok", true);
            h.put("audio", au);
            h.put("res", ra);
            h.put("bytes", txt.length());
        } catch (Exception e) {
            try { h.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) { }
        }
        return h;
    }

    // ---------- Reihenfolge der Zugänge, gestufte Wiederholung bei Bot-Sperre, Zwischenspeicher ----------

    /** Wie viele Zugänge am Anfang gleichzeitig versucht werden (IOS und ANDROID: beide liefern laut Messung alles). */
    private static final int PAR = 2;
    /** Wie viele Zugänge bei einer Sperre gestuft wiederholt werden. */
    private static final int RETRY_MAX = 2;
    private static final long CACHE_MS = 60L * 60 * 1000;
    private static final long REASK_MS = 20L * 1000;
    private static final int CACHE_MAX = 40;

    /** Fertige Antwort je Video: die Adressen gelten laut Diagnose 360 Minuten, wir halten sie 60. */
    private static final class Entry {
        final String json;
        final String ua;
        final long made;
        long served;

        Entry(String json, String ua, long now) {
            this.json = json;
            this.ua = ua;
            this.made = now;
            this.served = now;
        }
    }

    private static final java.util.LinkedHashMap<String, Entry> CACHE = new java.util.LinkedHashMap<>();

    private static Entry cacheGet(String videoId) {
        long now = System.currentTimeMillis();
        synchronized (CACHE) {
            Entry e = CACHE.get(videoId);
            if (e == null) return null;
            if (now - e.made > CACHE_MS) { CACHE.remove(videoId); return null; }
            if (now - e.served < REASK_MS) {
                CACHE.remove(videoId);
                android.util.Log.i("BTPERF", "erneute Anfrage binnen 20 s: Zwischenspeicher verworfen (" + videoId + ")");
                return null;
            }
            e.served = now;
            return e;
        }
    }

    private static void cachePut(String videoId, String json, String ua) {
        synchronized (CACHE) {
            CACHE.remove(videoId);
            CACHE.put(videoId, new Entry(json, ua, System.currentTimeMillis()));
            java.util.Iterator<String> it = CACHE.keySet().iterator();
            while (CACHE.size() > CACHE_MAX && it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    /** Thread-Vorrat für gleichzeitige Abfragen und Leseproben; nur Hintergrund-Threads, damit die App beenden kann. */
    private static volatile java.util.concurrent.ExecutorService POOL;

    private static java.util.concurrent.ExecutorService pool() {
        java.util.concurrent.ExecutorService p = POOL;
        if (p != null) return p;
        synchronized (NativeAudio.class) {
            if (POOL == null) {
                POOL = java.util.concurrent.Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "bt-stream");
                    t.setDaemon(true);
                    return t;
                });
            }
            return POOL;
        }
    }

    /** Besucherkennung: einmal je Sitzung holen und zwischenspeichern. */
    private static volatile String sessVd;

    private static String sessionVd() {
        String v = sessVd;
        if (v != null) return v;
        synchronized (NativeAudio.class) {
            if (sessVd == null) {
                String g = "";
                long t0 = System.currentTimeMillis();
                try { g = YtFetcher.vd(); } catch (Exception ignored) { }
                sessVd = g == null ? "" : g;
                android.util.Log.i("BTPOT", "Besucherkennung geholt (" + sessVd.length() + " Zeichen, " + (System.currentTimeMillis() - t0) + " ms)");
            }
            return sessVd;
        }
    }

    /** PO-Token, höchstens 8 Sekunden warten; das Erzeugen läuft danach weiter und füllt den Token-Vorrat von PoToken für den nächsten Versuch. */
    private static String mintLimited(final String vd) {
        long t0 = System.currentTimeMillis();
        try {
            java.util.concurrent.Future<String> f = pool().submit(() -> PoToken.mint(vd));
            String tok = f.get(8000, java.util.concurrent.TimeUnit.MILLISECONDS);
            android.util.Log.i("BTPOT", "PO-Token erzeugt (" + (tok == null ? 0 : tok.length()) + " Zeichen, " + (System.currentTimeMillis() - t0) + " ms)");
            return tok == null ? "" : tok;
        } catch (java.util.concurrent.TimeoutException e) {
            android.util.Log.i("BTPOT", "PO-Token: 8 s überschritten, weiter ohne Token");
            return "";
        } catch (Exception e) {
            android.util.Log.i("BTPOT", "PO-Token fehlgeschlagen: " + e.getMessage());
            return "";
        }
    }

    /** Zuletzt erfolgreicher Zugang, damit der nächste Start sofort richtig anfängt. */
    private static volatile String lastGood;

    private static int lastGoodIdx() {
        try {
            String n = lastGood;
            if (n == null) {
                android.content.Context cx = PoToken.ctx;
                if (cx == null) return -1;
                n = cx.getSharedPreferences("bt", android.content.Context.MODE_PRIVATE).getString("stream_client", "");
                lastGood = n;
            }
            if (n.isEmpty()) return -1;
            for (int i = 0; i < CLIENTS.length; i++) if ((CLIENTS[i][0] + " " + CLIENTS[i][1]).equals(n)) return i;
        } catch (Exception ignored) { }
        return -1;
    }

    /** Nur fuer diese Sitzung: der Zugang hat Adressen geliefert. Ob die Wiedergabe damit durchlaeuft, weiss erst die Seite. */
    private static void rememberGood(int idx) {
        try {
            if (idx < 0 || idx >= CLIENTS.length) return;
            lastGood = CLIENTS[idx][0] + " " + CLIENTS[idx][1];
        } catch (Exception ignored) { }
    }

    /** Die Seite meldet: mit diesem Zugang laeuft die Wiedergabe wirklich. Erst jetzt dauerhaft merken. */
    static org.json.JSONObject confirmGood(String cid) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("ok", true);
            if (cid == null || cid.isEmpty()) return o;
            String n = cid.trim();
            if (idxOf(n) < 0) { o.put("note", "unbekannter Zugang: " + n); return o; }
            lastGood = n;
            android.content.Context cx = PoToken.ctx;
            if (cx != null) cx.getSharedPreferences("bt", android.content.Context.MODE_PRIVATE).edit().putString("stream_client", n).apply();
            android.util.Log.i("BTPERF", "Zugang bestaetigt: " + n);
        } catch (Exception ignored) { }
        return o;
    }

    /** Die Wiedergabe ist mit diesem Zugang abgebrochen: aus dem Gedaechtnis werfen, damit der naechste Start woanders anfaengt. */
    private static void forgetGood(String name) {
        try {
            if (name == null || name.isEmpty()) return;
            if (lastGood != null && matchesAny(lastGood, name)) lastGood = "";      // Sitzungstreffer fallen lassen
            android.content.Context cx = PoToken.ctx;
            if (cx == null) return;
            android.content.SharedPreferences pr = cx.getSharedPreferences("bt", android.content.Context.MODE_PRIVATE);
            String g = pr.getString("stream_client", "");
            if (g == null || g.isEmpty() || !matchesAny(g, name)) return;           // nur den wirklich gespeicherten Zugang loeschen
            pr.edit().remove("stream_client").apply();
            android.util.Log.i("BTPERF", "Zugang verworfen: " + g);
        } catch (Exception ignored) { }
    }

    private static int idxOf(String n) {
        for (int i = 0; i < CLIENTS.length; i++) if ((CLIENTS[i][0] + " " + CLIENTS[i][1]).equals(n)) return i;
        return -1;
    }

    /** "ANDROID" trifft jede Android-Fassung, "ANDROID 20.10.38" nur diese eine. */
    private static boolean matches(String clientName, String wanted) {
        if (clientName == null || wanted == null) return false;
        String w = wanted.trim();
        if (w.isEmpty()) return false;
        return clientName.equals(w) || clientName.startsWith(w + " ");
    }

    /** Mehrere Zugaenge auf einmal, mit Komma getrennt: "ANDROID 20.10.38,ANDROID_VR 1.65.10". */
    private static boolean matchesAny(String clientName, String wantedList) {
        if (wantedList == null) return false;
        for (String w : wantedList.split(",")) if (matches(clientName, w)) return true;
        return false;
    }

    /** Grundreihenfolge aus der Diagnose, aber der zuletzt erfolgreiche Zugang zuerst. */
    private static int[] order() { return order(null); }

    private static int[] order(String skip) {
        int[] base = {1, 0, 2, 3, 4, 5};
        int g = lastGoodIdx();
        int[] o = new int[base.length];
        int k = 0;
        if (g >= 0) o[k++] = g;
        for (int b : base) if ((g < 0 || b != g) && k < o.length) o[k++] = b;
        int[] pref = k == o.length ? o : base;
        if (skip == null || skip.trim().isEmpty()) return pref;
        int[] tmp = new int[pref.length];
        int m = 0;
        for (int b : pref) if (!matchesAny(CLIENTS[b][0] + " " + CLIENTS[b][1], skip)) tmp[m++] = b;
        if (m == 0) return pref;                       // alles ausgeschlossen waere schlechter als nichts
        int[] res = new int[m];
        System.arraycopy(tmp, 0, res, 0, m);
        android.util.Log.i("BTPERF", "Zugang uebersprungen: " + skip + " (" + m + " von " + pref.length + " bleiben)");
        return res;
    }

    /** Bot-Sperre: die Antwort sagt LOGIN_REQUIRED oder UNPLAYABLE, oder der Grundtext spricht von der Bot-Prüfung. */
    static boolean botBlocked(String raw) {
        try {
            JSONObject ps = new JSONObject(raw).optJSONObject("playabilityStatus");
            if (ps == null) return false;
            String s = ps.optString("status", "");
            if ("LOGIN_REQUIRED".equals(s) || "UNPLAYABLE".equals(s) || "AGE_VERIFICATION_REQUIRED".equals(s)) return true;
            String r = (ps.optString("reason", "") + " " + ps.optString("messages", "")).toLowerCase(java.util.Locale.GERMAN);
            return r.contains("bot") || r.contains("melde dich an") || r.contains("anmelden")
                    || r.contains("sign in") || r.contains("bestätigen") || r.contains("confirm");
        } catch (Exception e) {
            return false;
        }
    }

    /** Dauerhaft nicht abspielbar (gelöscht, privat, gesperrt, nur für Mitglieder): da hilft keine Wiederholung. */
    static boolean permanent(String raw) {
        try {
            JSONObject ps = new JSONObject(raw).optJSONObject("playabilityStatus");
            if (ps == null) return false;
            String r = (ps.optString("reason", "") + " " + ps.optString("messages", "")).toLowerCase(java.util.Locale.GERMAN);
            if (r.trim().isEmpty()) return false;
            return r.contains("nicht verfügbar") || r.contains("nicht mehr verfügbar") || r.contains("privat")
                    || r.contains("private") || r.contains("removed") || r.contains("entfernt")
                    || r.contains("gelöscht") || r.contains("deleted") || r.contains("terminated")
                    || r.contains("mitglied") || r.contains("member") || r.contains("kostenpflichtig")
                    || r.contains("diesem land") || r.contains("your country");
        } catch (Exception e) {
            return false;
        }
    }

    private static String withPot(String url, String pot) {
        if (url == null || url.isEmpty() || pot == null || pot.isEmpty()) return url;
        if (url.matches(".*[?&]pot=.*")) return url;
        return url + (url.indexOf('?') < 0 ? "?" : "&") + "pot=" + pot;
    }

    /** Token an alle Adressen der getrennten Spuren hängen: Bild, Ton, weitere Tonspuren, Qualitätsstufen. */
    private static void potAd(JSONObject ad, String pot) throws Exception {
        if (ad == null || pot == null || pot.isEmpty()) return;
        potOne(ad.optJSONObject("v"), pot);
        potOne(ad.optJSONObject("a"), pot);
        JSONArray au = ad.optJSONArray("auds");
        for (int i = 0; au != null && i < au.length(); i++) {
            JSONObject t = au.optJSONObject(i);
            if (t != null) potOne(t.optJSONObject("f"), pot);
        }
        JSONArray op = ad.optJSONArray("opts");
        for (int i = 0; op != null && i < op.length(); i++) potOne(op.optJSONObject(i), pot);
    }

    private static void potOne(JSONObject f, String pot) throws Exception {
        if (f == null) return;
        String u = f.optString("url", "");
        if (!u.isEmpty()) f.put("url", withPot(u, pot));
    }

    /** Eine einzige Leseprobe bei 60 % der Datei, hartes Zeitlimit: false nur bei 403/410, Netzfehler und Zeitüberschreitung gelten als bestanden. */
    /** 1 = liefert, 0 = abgelehnt (403/410), -1 = unbewiesen (keine Antwort in der Zeit). */
    static int opensOnce(String url, String ua, long len) {
        if (url == null || url.isEmpty()) return 1;
        if (len <= 0) {
            try { len = Long.parseLong(android.net.Uri.parse(url).getQueryParameter("clen")); } catch (Exception e) { len = 8000000L; }
        }
        long off = len * 60 / 100;
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(PROBE_MS);
            h.setReadTimeout(PROBE_MS);
            h.setRequestProperty("User-Agent", ua);
            h.setRequestProperty("Range", "bytes=" + off + "-" + (off + 1023));
            int code = h.getResponseCode();
            return (code == 403 || code == 410) ? 0 : 1;
        } catch (Exception e) {
            return -1;                                   // Zeitgrenze oder Netzfehler: nichts bewiesen
        } finally {
            try { if (h != null) h.disconnect(); } catch (Exception ignored) { }
        }
    }

    static final int PROBE_MS = 1500;   // 700 ms war auf dem Handy regelmaessig zu knapp

    /** Bild und Ton gleichzeitig prüfen. 1 = beides liefert, 0 = eines abgelehnt, -1 = unbewiesen. */
    private static int quickOk(JSONObject ad, final String ua) throws Exception {
        final String vu = ad.getJSONObject("v").optString("url", "");
        final long vl = ad.getJSONObject("v").optLong("len", 0);
        final String au = ad.getJSONObject("a").optString("url", "");
        final long al = ad.getJSONObject("a").optLong("len", 0);
        java.util.concurrent.Future<Integer> fv = pool().submit(() -> opensOnce(vu, ua, vl));
        java.util.concurrent.Future<Integer> fa = pool().submit(() -> opensOnce(au, ua, al));
        long deadline = System.currentTimeMillis() + PROBE_MS + 200;
        int rv = waitOk(fv, deadline), ra = waitOk(fa, deadline);
        fv.cancel(true);
        fa.cancel(true);
        if (rv == 0 || ra == 0) return 0;
        if (rv < 0 || ra < 0) return -1;
        return 1;
    }

    private static int waitOk(java.util.concurrent.Future<Integer> f, long deadline) {
        try {
            long left = deadline - System.currentTimeMillis();
            if (left < 1) return -1;
            Integer b = f.get(left, java.util.concurrent.TimeUnit.MILLISECONDS);
            return b == null ? -1 : b;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Ergebnis eines Versuchs mit einem Zugang. */
    private static final class Shot {
        int idx = -1;
        org.json.JSONObject ans;
        org.json.JSONObject weak;
        String ua = "";
        String note = "";
        boolean blocked;
        boolean dead;
    }

    /** Ein Versuch: Abfrage, Auswahl der Spuren, eine kurze Leseprobe. Läuft im Hintergrund-Thread. */
    /** potPlayer gehoert in die Player-Anfrage (an die Video-ID gebunden), potGvs an die Medienadressen (an die Besucherkennung gebunden). */
    private static Shot shoot(String videoId, int idx, String vd, String potPlayer, String potGvs) {
        Shot s = new Shot();
        s.idx = idx;
        String[] c = CLIENTS[idx];
        String tag = (potPlayer != null && !potPlayer.isEmpty()) || (potGvs != null && !potGvs.isEmpty()) ? " +Besucherkennung+Token"
                : vd != null && !vd.isEmpty() ? " +Besucherkennung" : " ohne Besucherkennung";
        try {
            long t0 = System.currentTimeMillis();
            String raw = post(videoId, c, vd, potPlayer);
            long tp = System.currentTimeMillis() - t0;
            s.ua = c[3];
            String url = pickMuxed(raw);
            JSONObject ad = pickAdaptive(raw);
            if (url == null && ad == null) {
                s.blocked = botBlocked(raw);
                s.dead = permanent(raw);
                s.note = c[0] + " " + c[1] + tag + ": " + status(raw);
                android.util.Log.i("BTPERF", c[0] + tag + " Abfrage " + tp + " ms, keine Adresse: " + s.note);
                if (s.blocked) android.util.Log.i("BTPOT", "Sperre bei " + c[0] + " " + c[1] + tag + " (" + s.note + "), dauerhaft=" + s.dead);
                return s;
            }
            url = withPot(url, potGvs);
            potAd(ad, potGvs);
            long t1 = System.currentTimeMillis();
            int adR = ad != null ? quickOk(ad, c[3]) : 0;
            int muxR = (adR == 1 || url == null) ? 0 : opensOnce(url, c[3], 0);
            boolean adOk = adR == 1, muxOk = muxR == 1;
            boolean unbewiesen = adR < 0 || muxR < 0;
            long tq = System.currentTimeMillis() - t1;
            org.json.JSONObject a = new org.json.JSONObject();
            a.put("ok", true);
            a.put("cid", c[0] + " " + c[1]);
            org.json.JSONObject info = infoOf(raw);
            if (info != null) a.put("info", info);
            if (url != null) {
                a.put("url", url);
                String lu = LocalProxy.register(url, c[3]);
                if (lu != null) a.put("local", lu);
            }
            if (adOk || muxOk) {
                if (adOk) a.put("ad", ad);
                a.put("client", c[0] + tag + (adOk ? "" : " (nur Bild+Ton in einer Datei)"));
                s.ans = a;
            } else {
                if (ad != null) a.put("ad", ad);
                a.put("client", c[0] + tag);
                s.weak = a;
                s.note = c[0] + " " + c[1] + tag + (unbewiesen
                        ? ": Leseprobe ohne Antwort, unbewiesen"
                        : ": gesperrt (403 weiter hinten)");
            }
            android.util.Log.i("BTPERF", c[0] + tag + " Abfrage " + tp + " ms, Leseprobe " + tq + " ms, " + (s.ans != null ? "brauchbar" : "403 weiter hinten"));
        } catch (Exception e) {
            s.note = c[0] + " " + c[1] + tag + ": " + e.getMessage();
            android.util.Log.i("BTPERF", c[0] + tag + " Fehler: " + e.getMessage());
        }
        return s;
    }

    /**
     * Diagnose: alle Zugaenge nacheinander durchmessen. Fuer jeden werden die Adressen geholt und
     * nativ an drei Stellen gelesen (Anfang, Mitte, Ende). Nur so laesst sich sehen, welcher Zugang
     * eine Datei wirklich ganz ausliefert - im Browser blockt CORS diese Messung.
     */
    static org.json.JSONObject matrixJson(String videoId) {
        org.json.JSONObject out = new org.json.JSONObject();
        org.json.JSONArray arr = new org.json.JSONArray();
        try {
            String vd = sessionVd();
            String potGvs = vd.isEmpty() ? "" : mintLimited(vd);
            String potPlay = potGvs.isEmpty() ? "" : mintLimited(videoId);
            out.put("token", potGvs.length() + "/" + potPlay.length() + " Zeichen");
            for (String[] c : CLIENTS) {
                org.json.JSONObject row = new org.json.JSONObject();
                row.put("client", c[0] + " " + c[1]);
                long t0 = System.currentTimeMillis();
                try {
                    String raw = post(videoId, c, vd, potPlay);
                    row.put("ms", System.currentTimeMillis() - t0);
                    row.put("status", statusKurz(raw));
                    JSONObject ad = pickAdaptive(raw);
                    String url = withPot(pickMuxed(raw), potGvs);
                    potAd(ad, potGvs);
                    if (ad != null) {
                        JSONObject v = ad.optJSONObject("v"), a2 = ad.optJSONObject("a");
                        if (v != null) {
                            row.put("hoehe", v.optInt("h", 0));
                            row.put("itag", v.optInt("itag", 0));
                            row.put("bild", probeUrl(v.optString("url", ""), c[3], v.optLong("len", 0)));
                        }
                        if (a2 != null) row.put("ton", probeUrl(a2.optString("url", ""), c[3], a2.optLong("len", 0)));
                    }
                    if (url != null) row.put("einzeln", probeUrl(url, c[3], 0));
                    if (ad == null && url == null) row.put("hinweis", "keine Adresse");
                } catch (Exception e) {
                    row.put("fehler", String.valueOf(e.getMessage()));
                }
                arr.put(row);
            }
            out.put("ok", true);
            out.put("zugaenge", arr);
        } catch (Exception e) {
            try { out.put("error", String.valueOf(e.getMessage())); out.put("zugaenge", arr); } catch (Exception ignored) { }
        }
        return out;
    }

    private static String probeUrl(String u, String ua, long len) {
        if (u == null || u.isEmpty()) return "keine Adresse";
        if (len <= 0) {
            try { len = Long.parseLong(android.net.Uri.parse(u).getQueryParameter("clen")); } catch (Exception e) { len = 0; }
        }
        String mitte = len > 4096 ? String.valueOf(code(u, ua, len / 2)) : "-";
        String ende = len > 8192 ? String.valueOf(code(u, ua, len - 2048)) : "-";
        return "Anfang " + code(u, ua, 0) + " · Mitte " + mitte + " · Ende " + ende;
    }

    private static String code(String u, String ua, long off) {
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(u).openConnection();
            h.setConnectTimeout(5000);
            h.setReadTimeout(5000);
            h.setRequestProperty("User-Agent", ua);
            h.setRequestProperty("Range", "bytes=" + off + "-" + (off + 1023));
            return String.valueOf(h.getResponseCode());
        } catch (Exception e) {
            return "Fehler";
        } finally {
            try { if (h != null) h.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** Kanal, Aufrufe und Datum stehen schon in der Player-Antwort: kostet keinen zusaetzlichen Abruf. */
    private static org.json.JSONObject infoOf(String raw) {
        try {
            org.json.JSONObject d = new org.json.JSONObject(raw);
            org.json.JSONObject det = d.optJSONObject("videoDetails");
            org.json.JSONObject mf = d.optJSONObject("microformat");
            if (mf != null) mf = mf.optJSONObject("playerMicroformatRenderer");
            org.json.JSONObject o = new org.json.JSONObject();
            if (det != null) {
                if (!det.optString("author", "").isEmpty()) o.put("author", det.optString("author"));
                if (!det.optString("channelId", "").isEmpty()) o.put("channelId", det.optString("channelId"));
                if (!det.optString("viewCount", "").isEmpty()) o.put("views", det.optString("viewCount"));
                if (!det.optString("title", "").isEmpty()) o.put("title", det.optString("title"));
            }
            if (mf != null) {
                String pd = mf.optString("publishDate", "");
                if (pd.isEmpty()) pd = mf.optString("uploadDate", "");
                if (!pd.isEmpty()) o.put("published", pd);
                if (!o.has("views") && !mf.optString("viewCount", "").isEmpty()) o.put("views", mf.optString("viewCount"));
            }
            return o.length() > 0 ? o : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static org.json.JSONObject deliver(String videoId, Shot s, long t00, String how, boolean store) throws Exception {
        org.json.JSONObject a = s.ans != null ? s.ans : s.weak;
        if (s.ans == null) a.put("weak", true);      // Notnagel: liefert nur den Anfang, weiter hinten 403
        streamUa = s.ua;
        if (store) {
            rememberGood(s.idx);
            cachePut(videoId, a.toString(), s.ua);
        }
        android.util.Log.i("BTPERF", "Antwort (" + how + ") " + a.optString("client", "?") + " nach " + (System.currentTimeMillis() - t00) + " ms");
        return a;
    }

    static org.json.JSONObject streamJson(String videoId) { return streamJson(videoId, true, false, null); }

    static org.json.JSONObject streamJson(String videoId, boolean mitSpeicher) { return streamJson(videoId, mitSpeicher, false, null); }

    /**
     * mitSpeicher=false: die Diagnose (YtFetcher.potest) soll die frische Abfrage sehen und keine Spuren hinterlassen.
     * tokenErzwingen=true: die Seite hat beim Abspielen 403 bekommen, obwohl die Leseprobe durchging.
     * Dann wird gleich in Stufe 0 ein PO-Token geholt und an alle Adressen gehaengt, und das Ergebnis
     * wandert nicht in den Zwischenspeicher, weil das Token nur begrenzt gilt.
     */
    static org.json.JSONObject streamJson(String videoId, boolean mitSpeicher, boolean tokenErzwingen) { return streamJson(videoId, mitSpeicher, tokenErzwingen, null); }

    static org.json.JSONObject streamJson(String videoId, boolean mitSpeicher, boolean tokenErzwingen, String skip) {
        long t00 = System.currentTimeMillis();
        org.json.JSONObject out = new org.json.JSONObject();
        try {
            if (videoId == null || !videoId.matches("^[A-Za-z0-9_-]{11}$")) { out.put("error", "Ungültiges Video"); return out; }
            if (mitSpeicher && !tokenErzwingen) {
                Entry hit = cacheGet(videoId);
                if (hit != null) {
                    streamUa = hit.ua;
                    android.util.Log.i("BTPERF", "aus dem Zwischenspeicher nach " + (System.currentTimeMillis() - t00) + " ms");
                    return new org.json.JSONObject(hit.json);
                }
            } else {
                android.util.Log.i("BTPERF", "Diagnose: Zwischenspeicher übergangen");
            }
            final String vid = videoId;
            if (skip != null && !skip.trim().isEmpty()) {
                forgetGood(skip);
                synchronized (CACHE) { CACHE.remove(videoId); }      // sonst liefert der Zwischenspeicher genau den Zugang wieder, der abgebrochen ist
            }
            int[] ord = order(skip);
            StringBuilder all = new StringBuilder();
            Shot weak = null;
            java.util.LinkedHashSet<Integer> again = new java.util.LinkedHashSet<>();

            // Stufe 0: wie bisher mit Besucherkennung (auf dem Gerät bewiesener Normalweg), die ersten Zugänge gleichzeitig
            final String vd = sessionVd();
            final String potGvs0 = (tokenErzwingen && !vd.isEmpty()) ? mintLimited(vd) : null;
            // Inhalts-Token nur holen, wenn das Sitzungs-Token da ist: mint() haelt die Klassensperre,
            // sonst laufen zwei Versuche nacheinander in die Grenze und die Seite wartet umsonst.
            final String potPlay0 = (potGvs0 != null && !potGvs0.isEmpty()) ? mintLimited(videoId) : null;
            if (tokenErzwingen) {
                android.util.Log.i("BTPOT", "Erzwungen (403 beim Abspielen): Stufe 0 gleich mit beiden Token (Sitzung "
                        + (potGvs0 == null ? 0 : potGvs0.length()) + ", Inhalt "
                        + (potPlay0 == null ? 0 : potPlay0.length()) + " Zeichen)");
            }
            int par = Math.min(PAR, ord.length);
            java.util.concurrent.ExecutorCompletionService<Shot> cs = new java.util.concurrent.ExecutorCompletionService<>(pool());
            for (int i = 0; i < par; i++) {
                final int idx = ord[i];
                cs.submit(() -> shoot(vid, idx, vd, potPlay0, potGvs0));
            }
            for (int i = 0; i < par; i++) {
                Shot s;
                try { s = cs.take().get(); } catch (Exception e) { continue; }
                if (s.ans != null) return deliver(videoId, s, t00, "gleichzeitig", mitSpeicher);
                if (s.weak != null) { if (weak == null) weak = s; again.add(s.idx); }
                if (s.blocked && !s.dead) again.add(s.idx);
                if (!s.note.isEmpty()) { if (all.length() > 0) all.append(" | "); all.append(s.note); }
            }
            for (int i = par; i < ord.length; i++) {
                Shot s = shoot(videoId, ord[i], vd, potPlay0, potGvs0);
                if (s.ans != null) return deliver(videoId, s, t00, "nacheinander", mitSpeicher);
                if (s.weak != null) { if (weak == null) weak = s; again.add(s.idx); }
                if (s.blocked && !s.dead) again.add(s.idx);
                if (!s.note.isEmpty()) { if (all.length() > 0) all.append(" | "); all.append(s.note); }
            }

            // Stufe 1: dieselben Zugänge nackt (ohne Besucherkennung, ohne Cookies, ohne Token)
            // Stufe 2: mit Besucherkennung und PO-Token
            java.util.ArrayList<Integer> retry = new java.util.ArrayList<>();
            for (int b : ord) if (again.contains(b) && retry.size() < RETRY_MAX) retry.add(b);
            if (!retry.isEmpty()) {
                if (vd.isEmpty()) {
                    android.util.Log.i("BTPOT", "Stufe 1 und 2 entfallen: Stufe 0 lief schon ohne Besucherkennung");
                } else {
                    android.util.Log.i("BTPOT", "Stufe 1: " + retry.size() + " Zugang/Zugaenge erneut ohne Besucherkennung");
                    for (int idx : retry) {
                        Shot s = shoot(videoId, idx, null, null, null);
                        if (s.ans != null) return deliver(videoId, s, t00, "Stufe 1 ohne Besucherkennung", mitSpeicher);
                        if (s.weak != null) weak = s;
                        if (!s.note.isEmpty()) { if (all.length() > 0) all.append(" | "); all.append(s.note); }
                    }
                    String potGvs = mintLimited(vd);
                    String potPlay = potGvs.isEmpty() ? "" : mintLimited(videoId);
                    if (!potGvs.isEmpty() || !potPlay.isEmpty()) {
                        android.util.Log.i("BTPOT", "Stufe 2: erneut mit beiden Token (Sitzung " + potGvs.length()
                                + ", Inhalt " + potPlay.length() + " Zeichen)");
                        for (int idx : retry) {
                            Shot s = shoot(videoId, idx, vd, potPlay, potGvs);
                            if (s.ans != null) return deliver(videoId, s, t00, "Stufe 2 PO-Token", mitSpeicher);
                            if (s.weak != null) weak = s;
                            if (!s.note.isEmpty()) { if (all.length() > 0) all.append(" | "); all.append(s.note); }
                        }
                    }
                }
            }

            if (weak != null) return deliver(videoId, weak, t00, "Notnagel ohne Leseprobe", false);
            android.util.Log.i("BTPOT", "Stufe 3: aufgegeben (" + all + ")");
            out.put("error", all.length() == 0 ? "keine Antwort" : all.toString());
        } catch (Exception e) {
            try { out.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) { }
        }
        return out;
    }

    /** Bild (H.264, bis 1080p) und Ton (AAC) als getrennte Dateien: hohe Qualität, Zusammenspiel macht die Seite per MediaSource. */
    static JSONObject pickAdaptive(String raw) throws Exception {
        JSONObject o = new JSONObject(raw);
        JSONObject sd = o.optJSONObject("streamingData");
        if (sd == null) return null;
        JSONArray ad = sd.optJSONArray("adaptiveFormats");
        if (ad == null) return null;
        JSONObject bestV = null, bestA = null;
        int bestH = -1;
        JSONArray opts = new JSONArray();
        java.util.LinkedHashMap<String, JSONObject> trk = new java.util.LinkedHashMap<>();
        java.util.HashMap<String, Long> trkRate = new java.util.HashMap<>();
        JSONObject defA = null; long defRate = -1;
        long bestRate = -1;
        for (int i = 0; i < ad.length(); i++) {
            JSONObject f = ad.optJSONObject(i);
            if (f == null || f.optString("url", "").isEmpty()) continue;
            String mime = f.optString("mimeType", "");
            if (f.optLong("contentLength", 0) <= 0 || f.optJSONObject("indexRange") == null || f.optJSONObject("initRange") == null) continue;
            if (mime.startsWith("video/mp4") && (mime.contains("avc1") || mime.contains("av01"))) {
                int h = f.optInt("height", 0);
                JSONObject oo = fmt(f);
                oo.put("h", h);
                oo.put("fps", f.optInt("fps", 30));
                oo.put("codec", mime.contains("av01") ? "av1" : "avc");
                opts.put(oo);
                if (!mime.contains("avc1") || h > 1080) continue;
                if (h > bestH) { bestH = h; bestV = f; }
            } else if (mime.startsWith("audio/mp4") && mime.contains("mp4a")) {
                long rate = f.optInt("itag", 0) == 140 ? Long.MAX_VALUE : f.optLong("bitrate", 0);
                if (rate > bestRate) { bestRate = rate; bestA = f; }
                JSONObject at = f.optJSONObject("audioTrack");
                if (at != null) {
                    String tid = at.optString("id", "");
                    if (!tid.isEmpty()) {
                        Long pr = trkRate.get(tid);
                        if (pr == null || rate > pr) {
                            trkRate.put(tid, rate);
                            JSONObject tj = new JSONObject();
                            tj.put("id", tid);
                            String nm = at.optString("displayName", "");
                            tj.put("name", nm);
                            tj.put("lang", tid.contains(".") ? tid.substring(0, tid.indexOf('.')) : tid);
                            tj.put("def", at.optBoolean("audioIsDefault", false));
                            tj.put("auto", nm.toLowerCase().contains("auto") || tid.endsWith(".10"));
                            tj.put("f", fmt(f));
                            trk.put(tid, tj);
                        }
                        if (at.optBoolean("audioIsDefault", false) && rate > defRate) { defRate = rate; defA = f; }
                    }
                }
            }
        }
        if (bestV == null || bestA == null) return null;
        JSONObject r = new JSONObject();
        r.put("v", fmt(bestV));
        r.put("a", fmt(defA != null ? defA : bestA));
        if (trk.size() > 0) {
            JSONArray au = new JSONArray();
            for (JSONObject t : trk.values()) au.put(t);
            r.put("auds", au);
        }
        r.put("h", bestH);
        r.put("opts", opts);
        return r;
    }

    private static JSONObject fmt(JSONObject f) throws Exception {
        JSONObject x = new JSONObject();
        x.put("url", f.optString("url", ""));
        x.put("mime", f.optString("mimeType", ""));
        x.put("len", f.optLong("contentLength", 0));
        x.put("init", new JSONArray().put(f.getJSONObject("initRange").optLong("start", 0)).put(f.getJSONObject("initRange").optLong("end", 0)));
        x.put("idx", new JSONArray().put(f.getJSONObject("indexRange").optLong("start", 0)).put(f.getJSONObject("indexRange").optLong("end", 0)));
        x.put("dur", f.optLong("approxDurationMs", 0));
        return x;
    }

    /** Höchste Auflösung bis 720p aus den kombinierten Formaten (Video + Ton in einer Datei). */
    static String pickMuxed(String raw) throws Exception {
        JSONObject o = new JSONObject(raw);
        JSONObject sd = o.optJSONObject("streamingData");
        if (sd == null) return null;
        JSONArray fm = sd.optJSONArray("formats");
        if (fm == null) return null;
        String best = null;
        int bestH = -1;
        for (int i = 0; i < fm.length(); i++) {
            JSONObject f = fm.optJSONObject(i);
            if (f == null) continue;
            String url = f.optString("url", "");
            if (url.isEmpty() || !f.optString("mimeType", "").startsWith("video/mp4")) continue;
            int h = f.optInt("height", 0);
            int score = h <= 720 ? h : 0;
            if (score > bestH) { bestH = score; best = url; }
        }
        return best;
    }

    static Result resolve(String videoId) {
        Result r = new Result();
        String last = "keine Antwort";
        for (String[] c : CLIENTS) {
            try {
                String raw = post(videoId, c);
                List<String> urls = pickUrls(raw);
                if (!urls.isEmpty()) {
                    r.urls.addAll(urls);
                    r.ua = c[3];
                    return r;
                }
                last = status(raw);
            } catch (Exception e) {
                last = String.valueOf(e.getMessage());
            }
        }
        r.error = last;
        return r;
    }

    static String post(String videoId, String[] c) throws Exception { return post(videoId, c, null); }

    static String post(String videoId, String[] c, String vd) throws Exception { return post(videoId, c, vd, null); }

    static String post(String videoId, String[] c, String vd, String playerPot) throws Exception {
        JSONObject client = new JSONObject(c[4]);
        if (vd != null && !vd.isEmpty()) client.put("visitorData", vd);
        client.put("clientName", c[0]);
        client.put("clientVersion", c[1]);
        client.put("hl", "de");
        client.put("gl", "DE");
        JSONObject context = new JSONObject();
        context.put("client", client);
        JSONObject body = new JSONObject();
        body.put("context", context);
        body.put("videoId", videoId);
        body.put("contentCheckOk", true);
        body.put("racyCheckOk", true);
        if (playerPot != null && !playerPot.isEmpty()) body.put("serviceIntegrityDimensions", new JSONObject().put("poToken", playerPot));
        HttpURLConnection h = (HttpURLConnection) new URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection();
        h.setRequestMethod("POST");
        h.setDoOutput(true);
        h.setConnectTimeout(12000);
        h.setReadTimeout(15000);
        h.setRequestProperty("User-Agent", c[3]);
        h.setRequestProperty("Content-Type", "application/json");
        h.setRequestProperty("X-YouTube-Client-Name", c[2]);
        h.setRequestProperty("X-YouTube-Client-Version", c[1]);
        h.setRequestProperty("Origin", "https://www.youtube.com");
        h.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
        int code = h.getResponseCode();
        if (code >= 400) {
            String why = "";
            try {
                String eb = YtFetcher.readAll(h.getErrorStream());
                JSONObject eo = new JSONObject(eb).optJSONObject("error");
                if (eo != null) why = " " + eo.optString("status", "") + " " + eo.optString("message", "");
            } catch (Exception ignored) { }
            throw new Exception("HTTP " + code + (why.trim().isEmpty() ? "" : " " + why.trim().replaceAll("\\s+", " ")));
        }
        return YtFetcher.readAll(h.getInputStream());
    }

    /** Fuer die Zugangs-Matrix: "OK" oder der Grund, warum nicht. */
    static String statusKurz(String raw) {
        String s = status(raw);
        return "keine Audio-Adresse".equals(s) ? "OK" : s;
    }

    static String status(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            JSONObject ps = o.optJSONObject("playabilityStatus");
            if (ps != null) {
                String s = ps.optString("status", "");
                String why = ps.optString("reason", "");
                if (!s.isEmpty() && !"OK".equals(s)) return s + (why.isEmpty() ? "" : ": " + why);
            }
            return "keine Audio-Adresse";
        } catch (Exception e) {
            return "Antwort nicht lesbar";
        }
    }

    /** Reihenfolge: reiner Ton (AAC), dann kombinierter Stream (Video + Ton) als Ersatz. */
    static List<String> pickUrls(String raw) throws Exception {
        List<String> out = new ArrayList<>();
        JSONObject o = new JSONObject(raw);
        JSONObject sd = o.optJSONObject("streamingData");
        if (sd == null) return out;
        String audio = null;
        long bestRate = -1;
        JSONArray ad = sd.optJSONArray("adaptiveFormats");
        if (ad != null) {
            for (int i = 0; i < ad.length(); i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                if (url.isEmpty() || !mime.startsWith("audio/mp4")) continue;
                long rate = f.optLong("bitrate", 0);
                boolean is140 = f.optInt("itag", 0) == 140;
                if (is140) rate = Long.MAX_VALUE;
                if (rate > bestRate) {
                    bestRate = rate;
                    audio = url;
                }
            }
        }
        if (audio != null) out.add(audio);
        JSONArray fm = sd.optJSONArray("formats");
        if (fm != null) {
            for (int i = 0; i < fm.length(); i++) {
                JSONObject f = fm.optJSONObject(i);
                if (f == null) continue;
                String url = f.optString("url", "");
                if (!url.isEmpty() && f.optString("mimeType", "").startsWith("video/mp4")) {
                    out.add(url);
                    break;
                }
            }
        }
        return out;
    }
}
