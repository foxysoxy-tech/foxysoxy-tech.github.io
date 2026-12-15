package com.foxysoxy.bravetube;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lädt YouTube-Seiten mit den Cookies des angemeldeten Kontos und liest Videos und Playlists aus ytInitialData. */
final class YtFetcher {
    private YtFetcher() {}

    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final Pattern PLAYLIST_ID = Pattern.compile("^[A-Za-z0-9_-]{2,64}$");
    private static final Pattern DURATION = Pattern.compile("\"text\":\"(\\d{1,2}(?::\\d{2}){1,2})\"");
    private static final String[] VIDEO_KEYS = {
            "videoRenderer", "playlistVideoRenderer", "compactVideoRenderer", "gridVideoRenderer",
            "videoWithContextRenderer", "playlistPanelVideoRenderer"};
    private static final String[] PLAYLIST_KEYS = {"gridPlaylistRenderer", "playlistRenderer", "compactPlaylistRenderer"};

    /** Holt einen Byte-Bereich vom Videoserver selbst (wie der Ton im Hintergrund): arg = "von bis adresse". Gibt Status und Daten (Base64) zurück. */
    static JSONObject rangeFetch(String arg) {
        JSONObject out = new JSONObject();
        HttpURLConnection c = null;
        try {
            out.put("ok", true);
            if ("probe".equals(arg)) { out.put("probe", true); return out; }
            String[] p = String.valueOf(arg).split(" ", 3);
            if (p.length < 3) { out.put("error", "Ungültige Anfrage"); return out; }
            long a = Long.parseLong(p[0]);
            long b = Long.parseLong(p[1]);
            String url = p[2];
            if (b < a || b - a > 2_000_000L || !url.startsWith("https://") || !url.contains(".googlevideo.com/")) { out.put("error", "Ungültiger Bereich"); return out; }
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", NativeAudio.streamUa.isEmpty() ? UA : NativeAudio.streamUa);
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Range", "bytes=" + a + "-" + b);
            int code = c.getResponseCode();
            out.put("status", code);
            if (code != 200 && code != 206) { out.put("msg", String.valueOf(c.getResponseMessage())); return out; }
            long want = b - a + 1;
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream((int) Math.min(want, 1 << 20));
            byte[] buf = new byte[32768];
            long got = 0;
            while (got < want) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, want - got));
                if (r < 0) break;
                bo.write(buf, 0, r);
                got += r;
            }
            out.put("n", got);
            out.put("b64", android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP));
            StreamProxy.last = "Bereich " + a + "-" + b + " -> " + code + ", " + got + " Byte";
        } catch (Exception e) {
            try { out.put("error", e.getClass().getSimpleName() + " " + e.getMessage()); } catch (Exception ignored) { }
            StreamProxy.last = "Bereich Fehler " + e.getClass().getSimpleName() + " " + e.getMessage();
        } finally {
            try { if (c != null) c.disconnect(); } catch (Exception ignored) { }
        }
        return out;
    }

    static JSONObject fetch(String kind, String arg, String cookie) {
        try {
            String url;
            switch (kind) {
                case "home": url = "https://www.youtube.com/"; break;
                case "more": return fetchMore(arg, cookie);
                case "stream": {
                    // "ID" wie bisher; "ID|pot" erzwingt beide PO-Token (403 beim Abspielen);
                    // "ID|pot|skip=ANDROID 20.10.38" laesst diesen Zugang aus, weil seine Streams abgebrochen sind.
                    String svid = arg == null ? "" : arg;
                    boolean mitToken = false;
                    String skip = null;
                    int bar = svid.indexOf('|');
                    if (bar > 0) {
                        String rest = svid.substring(bar + 1);
                        svid = svid.substring(0, bar);
                        for (String teil : rest.split("\\|")) {
                            String t = teil.trim();
                            if ("pot".equals(t)) mitToken = true;
                            else if (t.startsWith("skip=")) skip = t.substring(5).trim();
                        }
                    }
                    if (mitToken || skip != null) return NativeAudio.streamJson(svid, false, mitToken, skip);
                    return NativeAudio.streamJson(svid, true);
                }
                case "streamok": return NativeAudio.confirmGood(arg);
                case "matrix": return NativeAudio.matrixJson(arg);
                case "hls": return NativeAudio.hlsInfo(arg);
                case "proxy": { JSONObject po = new JSONObject(); po.put("ok", true); po.put("last", StreamProxy.last); po.put("n", StreamProxy.count); return po; }
                case "range": return rangeFetch(arg);
                case "clients": return ClientProbe.run(arg);
                case "state": return videoState(arg, cookie);
                case "webprobe": return webProbe(arg, cookie);
                case "potest": return potest(arg, cookie);
                case "comments": return commentsPage(arg, cookie);
                case "like": return doLike(arg, cookie);
                case "subscribe": return doSubscribe(arg, cookie);
                case "comment": return doComment(arg, cookie);
                case "report": return reportWatch(arg, cookie);
                case "unhist": return removeFromHistory(arg, cookie);
                case "pladd": return addToPlaylist(arg, cookie);
                case "castlist": return TvCast.list();
                case "castplay": return TvCast.play(arg);
                case "castctl": return TvCast.ctl(arg);
                case "caps": return capsList(arg, cookie);
                case "capget": return capsGet(arg);
                case "history": url = "https://www.youtube.com/feed/history"; break;
                case "wl": url = "https://www.youtube.com/playlist?list=WL"; break;
                case "playlists": url = "https://www.youtube.com/feed/playlists"; break;
                case "playlist":
                    if (arg == null || !PLAYLIST_ID.matcher(arg).matches()) return error("Ungültige Playlist");
                    url = "https://www.youtube.com/playlist?list=" + arg;
                    break;
                default: return error("Unbekannte Anfrage");
            }
            if (cookie == null || !cookie.contains("SAPISID=")) return error("login");

            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml");
            c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5");
            c.setRequestProperty("Cookie", cookie);
            int code = c.getResponseCode();
            String finalHost = c.getURL().getHost() == null ? "" : c.getURL().getHost();
            if (code >= 400) return error("YouTube antwortet nicht (HTTP " + code + ")");
            String html = readAll(c.getInputStream());
            if (finalHost.contains("consent.youtube.com") || finalHost.contains("accounts.google.com")) return error("login");
            if (html.contains("\"LOGGED_IN\":false")) return error("login");

            JSONObject data = extractInitialData(html);
            if (data == null) return error("YouTube-Seite konnte nicht gelesen werden");

            JSONArray videos = new JSONArray();
            JSONArray playlists = new JSONArray();
            String[] next = new String[1];
            walk(data, videos, playlists, new HashSet<>(), new HashSet<>(), 0, next);
            remember(html);

            JSONObject res = new JSONObject();
            res.put("ok", true);
            if (next[0] != null) res.put("next", next[0]);
            res.put("videos", videos);
            res.put("playlists", playlists);
            res.put("at", System.currentTimeMillis());
            return res;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    // ---------- Weitere Videos nachladen (Fortsetzung) ----------
    private static volatile String apiKey = "";
    private static volatile String clientVersion = "";
    private static volatile String visitorData = "";

    private static String firstMatch(String html, String regex) {
        Matcher m = Pattern.compile(regex).matcher(html);
        return m.find() ? m.group(1) : "";
    }

    static void remember(String html) {
        String k = firstMatch(html, "\"INNERTUBE_API_KEY\":\"([^\"]+)\"");
        String v = firstMatch(html, "\"INNERTUBE_CONTEXT_CLIENT_VERSION\":\"([^\"]+)\"");
        String d = firstMatch(html, "\"VISITOR_DATA\":\"([^\"]+)\"");
        if (!k.isEmpty()) apiKey = k;
        if (!v.isEmpty()) clientVersion = v;
        if (!d.isEmpty()) visitorData = d;
    }

    private static String cookieValue(String cookie, String name) {
        for (String part : cookie.split(";")) {
            String p = part.trim();
            if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        }
        return "";
    }

    static String sapisidHash(String cookie) throws Exception {
        long ts = System.currentTimeMillis() / 1000;
        String sid = cookieValue(cookie, "SAPISID");
        String s1 = cookieValue(cookie, "__Secure-1PAPISID");
        String s3 = cookieValue(cookie, "__Secure-3PAPISID");
        if (sid.isEmpty()) sid = s3.isEmpty() ? s1 : s3;
        if (sid.isEmpty()) return null;
        StringBuilder out = new StringBuilder("SAPISIDHASH " + ts + "_" + sha1(ts + " " + sid + " https://www.youtube.com"));
        if (!s1.isEmpty()) out.append(" SAPISID1PHASH ").append(ts).append('_').append(sha1(ts + " " + s1 + " https://www.youtube.com"));
        if (!s3.isEmpty()) out.append(" SAPISID3PHASH ").append(ts).append('_').append(sha1(ts + " " + s3 + " https://www.youtube.com"));
        return out.toString();
    }

    private static String sha1(String in) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] h = md.digest(in.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : h) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    static JSONObject fetchMore(String token, String cookie) {
        try {
            if (token == null || token.length() < 10 || token.length() > 8000) return error("Ungültige Fortsetzung");
            if (cookie == null || !cookie.contains("SAPISID=")) return error("login");
            loadConfig(cookie);
            if (apiKey.isEmpty()) return error("YouTube-Konfiguration nicht gefunden");

            JSONObject client = new JSONObject();
            client.put("clientName", "WEB");
            client.put("clientVersion", clientVersion.isEmpty() ? "2.20250101.00.00" : clientVersion);
            client.put("hl", "de");
            client.put("gl", "DE");
            if (!visitorData.isEmpty()) client.put("visitorData", visitorData);
            JSONObject context = new JSONObject();
            context.put("client", client);
            JSONObject body = new JSONObject();
            body.put("context", context);
            body.put("continuation", token);

            HttpURLConnection c = (HttpURLConnection) new URL("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false&key=" + apiKey).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5");
            c.setRequestProperty("Origin", "https://www.youtube.com");
            c.setRequestProperty("X-Origin", "https://www.youtube.com");
            c.setRequestProperty("X-Goog-AuthUser", "0");
            c.setRequestProperty("X-Youtube-Client-Name", "1");
            c.setRequestProperty("X-Youtube-Client-Version", clientVersion);
            if (!visitorData.isEmpty()) c.setRequestProperty("X-Goog-Visitor-Id", visitorData);
            c.setRequestProperty("Cookie", cookie);
            String auth = sapisidHash(cookie);
            if (auth != null) c.setRequestProperty("Authorization", auth);
            c.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
            int code = c.getResponseCode();
            if (code >= 400) return error("YouTube antwortet nicht (HTTP " + code + ")");
            JSONObject data = new JSONObject(readAll(c.getInputStream()));

            JSONArray videos = new JSONArray();
            JSONArray playlists = new JSONArray();
            String[] next = new String[1];
            walk(data, videos, playlists, new HashSet<>(), new HashSet<>(), 0, next);
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("videos", videos);
            res.put("playlists", playlists);
            if (next[0] != null) res.put("next", next[0]);
            res.put("at", System.currentTimeMillis());
            return res;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    // ---------- Video-Funktionen mit Konto: Status, Kommentare, Like, Abonnieren ----------
    static String vd() {
        try { loadConfig(""); } catch (Exception e) { }
        return visitorData;
    }

    static void loadConfig(String cookie) throws Exception {
        if (!apiKey.isEmpty()) return;
        HttpURLConnection c = (HttpURLConnection) new URL("https://www.youtube.com/").openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5");
        c.setRequestProperty("Cookie", cookie);
        remember(readAll(c.getInputStream()));
    }

    private static JSONObject baseBody() throws Exception {
        JSONObject client = new JSONObject();
        client.put("clientName", "WEB");
        client.put("clientVersion", clientVersion.isEmpty() ? "2.20250101.00.00" : clientVersion);
        client.put("hl", "de");
        client.put("gl", "DE");
        if (!visitorData.isEmpty()) client.put("visitorData", visitorData);
        JSONObject context = new JSONObject();
        context.put("client", client);
        context.put("user", new JSONObject().put("lockedSafetyMode", false));
        context.put("request", new JSONObject().put("useSsl", true));
        JSONObject body = new JSONObject();
        body.put("context", context);
        return body;
    }

    static String postRaw(String endpoint, JSONObject body, String cookie) throws Exception {
        loadConfig(cookie);
        if (apiKey.isEmpty()) throw new Exception("YouTube-Konfiguration nicht gefunden");
        HttpURLConnection c = (HttpURLConnection) new URL("https://www.youtube.com/youtubei/v1/" + endpoint + "?prettyPrint=false&key=" + apiKey).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5");
        c.setRequestProperty("Origin", "https://www.youtube.com");
        c.setRequestProperty("X-Origin", "https://www.youtube.com");
        c.setRequestProperty("X-Goog-AuthUser", "0");
        c.setRequestProperty("X-Youtube-Client-Name", "1");
        c.setRequestProperty("X-Youtube-Client-Version", clientVersion);
        if (!visitorData.isEmpty()) c.setRequestProperty("X-Goog-Visitor-Id", visitorData);
        c.setRequestProperty("Cookie", cookie);
        String auth = sapisidHash(cookie);
        if (auth != null) c.setRequestProperty("Authorization", auth);
        c.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
        int code = c.getResponseCode();
        if (code >= 400) {
            String why = "";
            try {
                java.io.InputStream es = c.getErrorStream();
                if (es != null) {
                    JSONObject eo = new JSONObject(readAll(es)).optJSONObject("error");
                    if (eo != null) why = eo.optString("message", "") + " " + eo.optString("status", "");
                }
            } catch (Exception ignored) { }
            if (code == 401 || code == 403) why = (why + " Bitte in den Einstellungen neu bei YouTube anmelden.").trim();
            throw new Exception("YouTube antwortet nicht (HTTP " + code + (why.trim().isEmpty() ? "" : ": " + why.trim()) + ")");
        }
        return readAll(c.getInputStream());
    }

    private static boolean loggedOut(String cookie) {
        return cookie == null || !cookie.contains("SAPISID=");
    }

    static Object findFirst(Object o, String key, int depth) {
        if (o == null || depth > 80) return null;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            if (j.has(key)) return j.opt(key);
            java.util.Iterator<String> it = j.keys();
            while (it.hasNext()) {
                Object r = findFirst(j.opt(it.next()), key, depth + 1);
                if (r != null) return r;
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                Object r = findFirst(a.opt(i), key, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    static void findAll(Object o, String key, java.util.List<JSONObject> out, int depth) {
        if (o == null || depth > 80) return;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            JSONObject hit = j.optJSONObject(key);
            if (hit != null) out.add(hit);
            java.util.Iterator<String> it = j.keys();
            while (it.hasNext()) findAll(j.opt(it.next()), key, out, depth + 1);
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) findAll(a.opt(i), key, out, depth + 1);
        }
    }

    /** Test: angemeldeter Web-Zugang – was liefert YouTube an Formaten, und lässt sich weit hinten in einer Datei lesen? */
    static JSONObject webProbe(String videoId, String cookie) {
        try {
            if (videoId == null || !PLAYLIST_ID.matcher(videoId).matches()) return error("Ungültiges Video");
            if (loggedOut(cookie)) return error("login");
            JSONObject b = baseBody();
            b.put("videoId", videoId);
            b.put("contentCheckOk", true);
            b.put("racyCheckOk", true);
            JSONObject o = new JSONObject(postRaw("player", b, cookie));
            JSONObject ps = o.optJSONObject("playabilityStatus");
            String st = ps == null ? "?" : (ps.optString("status", "?") + " " + ps.optString("reason", "")).trim();
            JSONObject sd = o.optJSONObject("streamingData");
            JSONObject out = new JSONObject();
            out.put("ok", true);
            if (sd == null) { out.put("summary", "Angemeldeter Web-Zugang: keine Streams (" + st + ")"); return out; }
            JSONArray ad = sd.optJSONArray("adaptiveFormats");
            JSONArray fm = sd.optJSONArray("formats");
            int total = ad == null ? 0 : ad.length(), withUrl = 0, cipher = 0;
            java.util.TreeSet<Integer> hs = new java.util.TreeSet<>();
            java.util.HashSet<String> langs = new java.util.HashSet<>();
            String testUrl = null;
            long testLen = 0;
            for (int i = 0; i < total; i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null) continue;
                boolean u = !f.optString("url", "").isEmpty();
                if (u) withUrl++; else if (f.has("signatureCipher") || f.has("cipher")) cipher++;
                String mime = f.optString("mimeType", "");
                if (mime.startsWith("video/") && f.optInt("height", 0) > 0) hs.add(f.optInt("height", 0));
                JSONObject at = f.optJSONObject("audioTrack");
                if (at != null) langs.add(at.optString("displayName", at.optString("id", "?")));
                if (u && testUrl == null && mime.startsWith("video/mp4") && f.optLong("contentLength", 0) > 2000000) {
                    testUrl = f.optString("url", "");
                    testLen = f.optLong("contentLength", 0);
                }
            }
            int fmUrl = 0;
            if (fm != null) for (int i = 0; i < fm.length(); i++) { JSONObject f = fm.optJSONObject(i); if (f != null && !f.optString("url", "").isEmpty()) fmUrl++; }
            String far = "nicht getestet (keine Adresse ohne Entschlüsselung)";
            if (testUrl != null) {
                try {
                    long from = (long) (testLen * 0.6);
                    HttpURLConnection h = (HttpURLConnection) new URL(testUrl).openConnection();
                    h.setConnectTimeout(12000);
                    h.setReadTimeout(15000);
                    h.setRequestProperty("User-Agent", UA);
                    h.setRequestProperty("Range", "bytes=" + from + "-" + (from + 4095));
                    far = "HTTP " + h.getResponseCode();
                    h.disconnect();
                } catch (Exception e) { far = "Fehler " + e.getMessage(); }
            }
            StringBuilder sb = new StringBuilder("Angemeldeter Web-Zugang (" + st + "): ");
            sb.append(total).append(" getrennte Spuren, davon ").append(withUrl).append(" mit direkter Adresse, ").append(cipher).append(" verschlüsselt");
            sb.append("; Qualitäten: ").append(hs.isEmpty() ? "keine" : hs.toString());
            sb.append("; Tonspuren: ").append(langs.isEmpty() ? "keine Sprachliste" : langs.toString());
            sb.append("; fertige Dateien mit Adresse: ").append(fmUrl);
            sb.append("; HLS: ").append(sd.optString("hlsManifestUrl", "").isEmpty() ? "nein" : "ja");
            sb.append("; Lesetest weit hinten: ").append(far);
            out.put("summary", sb.toString());
            return out;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** Test: PO-Token erzeugen und prüfen, ob getrennte Spuren damit weit hinten lesbar sind. */
    static JSONObject potest(String videoId, String cookie) {
        try {
            if (videoId == null || !PLAYLIST_ID.matcher(videoId).matches()) return error("Ungültiges Video");
            loadConfig(cookie == null ? "" : cookie);
            String vd = visitorData;
            if (vd.isEmpty()) return error("keine visitorData");
            long t0 = System.currentTimeMillis();
            String tok;
            try { tok = PoToken.mint(vd); } catch (Exception e) { JSONObject o = new JSONObject(); o.put("ok", true); o.put("summary", "PO-Token: FEHLER bei " + e.getMessage()); return o; }
            long ms = System.currentTimeMillis() - t0;
            StringBuilder sb = new StringBuilder("PO-Token erzeugt (" + tok.length() + " Zeichen, " + ms + " ms). ");
            for (int k = 0; k < 2; k++) {
                String[] c = NativeAudio.CLIENTS[k];
                try {
                    JSONObject o = new JSONObject(NativeAudio.post(videoId, c, vd));
                    JSONObject sd = o.optJSONObject("streamingData");
                    JSONArray ad = sd == null ? null : sd.optJSONArray("adaptiveFormats");
                    String url = null;
                    long len = 0;
                    int n = ad == null ? 0 : ad.length();
                    for (int i = 0; i < n; i++) {
                        JSONObject f = ad.optJSONObject(i);
                        if (f != null && !f.optString("url", "").isEmpty() && f.optString("mimeType", "").startsWith("video/mp4") && f.optLong("contentLength", 0) > 2000000) { url = f.optString("url", ""); len = f.optLong("contentLength", 0); break; }
                    }
                    sb.append(c[0]).append(": ").append(n).append(" Spuren");
                    if (url == null) { sb.append(", keine Adresse; "); continue; }
                    sb.append(", weit hinten ohne Token ").append(farCode(url, c[3], len)).append(", mit Token ").append(farCode(url + "&pot=" + tok, c[3], len)).append("; ");
                } catch (Exception e) { sb.append(c[0]).append(": ").append(e.getMessage()).append("; "); }
            }
            try {
                String tokV = PoToken.mint(videoId);
                sb.append("Matrix (Spieler-Token Video-ID): ");
                for (int k = 0; k < 2; k++) {
                    String[] c = NativeAudio.CLIENTS[k];
                    for (int m = 0; m < 3; m++) {
                        String playerPot = m == 0 ? null : tokV;
                        String streamPot = m == 2 ? tokV : tok;
                        JSONObject o = new JSONObject(NativeAudio.post(videoId, c, vd, playerPot));
                        JSONObject sd = o.optJSONObject("streamingData");
                        JSONArray ad = sd == null ? null : sd.optJSONArray("adaptiveFormats");
                        String url = null; long len = 0;
                        int n = ad == null ? 0 : ad.length();
                        for (int i = 0; i < n; i++) {
                            JSONObject f = ad.optJSONObject(i);
                            if (f != null && !f.optString("url", "").isEmpty() && f.optString("mimeType", "").startsWith("video/mp4") && f.optLong("contentLength", 0) > 2000000) { url = f.optString("url", ""); len = f.optLong("contentLength", 0); break; }
                        }
                        sb.append(c[0]).append(m == 0 ? " ohne/VisitorToken " : m == 1 ? " SpielerVideoID/VisitorToken " : " SpielerVideoID/VideoIDToken ");
                        if (url == null) sb.append("keine Adresse; ");
                        else sb.append(farCode(url + "&pot=" + streamPot, c[3], len)).append("; ");
                    }
                }
            } catch (Exception e) { sb.append("Matrix Fehler: ").append(e.getMessage()).append("; "); }
            try {
                String raw = NativeAudio.post(videoId, NativeAudio.CLIENTS[1], vd);
                JSONObject ad = NativeAudio.pickAdaptive(raw);
                sb.append("Auswahl IOS: ");
                if (ad == null) sb.append("keine nutzbaren getrennten Spuren");
                else {
                    String ua = NativeAudio.CLIENTS[1][3];
                    JSONObject fv = ad.getJSONObject("v"), fa = ad.getJSONObject("a");
                    sb.append("bis ").append(ad.optInt("h")).append("p, ").append(ad.getJSONArray("opts").length()).append(" Video-Optionen, Tonspuren ").append(ad.has("auds") ? ad.getJSONArray("auds").length() : 0)
                      .append(", Video weit hinten ").append(farCode(fv.optString("url"), ua, fv.optLong("len")))
                      .append(", Ton weit hinten ").append(farCode(fa.optString("url"), ua, fa.optLong("len")));
                }
            } catch (Exception e) { sb.append("Auswahl IOS Fehler: ").append(e.getMessage()); }
            try {
                String raw = NativeAudio.post(videoId, NativeAudio.CLIENTS[1], vd);
                JSONObject ad = NativeAudio.pickAdaptive(raw);
                if (ad != null) {
                    String ua = NativeAudio.CLIENTS[1][3];
                    sb.append("; Streifen Video: ").append(NativeAudio.farDetail(ad.getJSONObject("v").optString("url"), ua, ad.getJSONObject("v").optLong("len")))
                      .append("; Ton: ").append(NativeAudio.farDetail(ad.getJSONObject("a").optString("url"), ua, ad.getJSONObject("a").optLong("len")));
                }
                JSONObject sj = NativeAudio.streamJson(videoId, false);
                sb.append("; streamJson: ").append(sj.optString("client", sj.optString("error", "?"))).append(sj.has("ad") ? " mit getrennten Spuren" : " ohne getrennte Spuren");
            } catch (Exception e) { sb.append("; Diagnose Fehler: ").append(e.getMessage()); }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("summary", sb.toString());
            return out;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static String farCode(String url, String ua, long len) {
        try {
            long from = (long) (len * 0.6);
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(12000);
            h.setReadTimeout(15000);
            h.setRequestProperty("User-Agent", ua);
            h.setRequestProperty("Range", "bytes=" + from + "-" + (from + 4095));
            int code = h.getResponseCode();
            h.disconnect();
            return "HTTP " + code;
        } catch (Exception e) { return "Fehler " + e.getMessage(); }
    }

    static JSONObject videoState(String videoId, String cookie) {
        try {
            if (videoId == null || !PLAYLIST_ID.matcher(videoId).matches()) return error("Ungültiges Video");
            if (loggedOut(cookie)) return error("login");
            JSONObject b = baseBody();
            b.put("videoId", videoId);
            String raw = postRaw("next", b, cookie);
            return parseState(raw);
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static JSONObject parseState(String raw) throws Exception {
        JSONObject d = new JSONObject(raw);
        JSONObject res = new JSONObject();
        res.put("ok", true);
        String like = firstMatch(raw, "\"likeStatus\":\"(\\w+)\"");
        if (!like.isEmpty()) res.put("likeStatus", like);
        // Anzahl der Likes und Abonnenten fuer die Infozeile. Mehrere Schreibweisen, je nach Oberflaeche,
        // die YouTube gerade ausliefert. Was nicht gefunden wird, bleibt leer und die Seite zeigt es nicht an.
        String likes = firstMatch(raw, "\"likeCountIfIndifferent\":\\x7B\"content\":\"([^\"]+)\"");
        if (likes.isEmpty()) likes = firstMatch(raw, "\"likeCountIfLiked\":\\x7B\"content\":\"([^\"]+)\"");
        if (likes.isEmpty()) likes = firstMatch(raw, "\"accessibilityText\":\"([\\d.,\\u00a0 ]+) Mal mit");
        if (likes.isEmpty()) likes = firstMatch(raw, "\"likeCount\":\"?([\\d]+)");
        if (!likes.isEmpty()) res.put("likes", likes.trim());
        String subs = firstMatch(raw, "\"subscriberCountText\":\\x7B\"simpleText\":\"([^\"]+)\"");
        if (subs.isEmpty()) subs = firstMatch(raw, "\"subscriberCountText\":[\\s\\S]{0,400}?\"simpleText\":\"([^\"]+)\"");
        if (subs.isEmpty()) subs = firstMatch(raw, "\"subscriberCountText\":[\\s\\S]{0,400}?\"text\":\"([^\"]+)\"");
        if (!subs.isEmpty()) res.put("subs", subs.trim());
        android.util.Log.i("BTPERF", "Infozeile: Likes=" + (likes.isEmpty() ? "-" : likes) + " Abonnenten=" + (subs.isEmpty() ? "-" : subs));
        Object sb = findFirst(d, "subscribeButtonRenderer", 0);
        if (sb instanceof JSONObject) {
            JSONObject sr = (JSONObject) sb;
            if (sr.has("subscribed")) res.put("subscribed", sr.optBoolean("subscribed", false));
            String cid = sr.optString("channelId", "");
            if (!cid.isEmpty()) res.put("channelId", cid);
        }
        if (!res.has("subscribed")) {
            String sub = firstMatch(raw, "\"subscribed\":(true|false)");
            if (!sub.isEmpty()) res.put("subscribed", "true".equals(sub));
        }
        Object owner = findFirst(d, "videoOwnerRenderer", 0);
        JSONObject ow = owner instanceof JSONObject ? (JSONObject) owner : null;
        if (!res.has("channelId") && ow != null) {
            Object be = findFirst(ow, "browseEndpoint", 0);
            if (be instanceof JSONObject) {
                String id = ((JSONObject) be).optString("browseId", "");
                if (id.startsWith("UC")) res.put("channelId", id);
            }
        }
        if (!res.has("channelId")) {
            String cid = firstMatch(raw, "\"channelId\":\"(UC[\\w-]{22})\"");
            if (!cid.isEmpty()) res.put("channelId", cid);
        }
        JSONObject info = new JSONObject();
        Object pi = findFirst(d, "videoPrimaryInfoRenderer", 0);
        if (pi instanceof JSONObject) {
            JSONObject p = (JSONObject) pi;
            info.put("title", text(p.opt("title")));
            info.put("when", text(p.opt("dateText")));
            Object vc = findFirst(p, "videoViewCountRenderer", 0);
            if (vc instanceof JSONObject) info.put("views", text(((JSONObject) vc).opt("viewCount")));
        }
        if (ow != null) info.put("channel", text(ow.opt("title")));
        Object si = findFirst(d, "videoSecondaryInfoRenderer", 0);
        if (si instanceof JSONObject) {
            JSONObject sec = (JSONObject) si;
            JSONObject ad = sec.optJSONObject("attributedDescription");
            String desc = ad != null ? ad.optString("content", "") : "";
            if (desc.isEmpty()) desc = text(sec.opt("description"));
            info.put("desc", desc);
        }
        if (!info.has("desc") || info.optString("desc", "").isEmpty()) {
            // Neuere YouTube-Antworten legen die Beschreibung in ein eigenes Feld.
            String desc = "";
            Object ab = findFirst(d, "attributedDescriptionBodyText", 0);
            if (ab instanceof JSONObject) desc = ((JSONObject) ab).optString("content", "");
            if (desc.isEmpty()) {
                Object db = findFirst(d, "descriptionBodyText", 0);
                if (db != null) desc = text(db);
            }
            if (desc.isEmpty()) {
                Object ad2 = findFirst(d, "attributedDescription", 0);
                if (ad2 instanceof JSONObject) desc = ((JSONObject) ad2).optString("content", "");
            }
            info.put("desc", desc);
        }
        info.put("live", raw.contains("\"isLive\":true"));
        info.put("chat", raw.contains("\"liveChatRenderer\""));
        res.put("info", info);
        // Fortsetzung für Kommentare
        java.util.List<JSONObject> sections = new java.util.ArrayList<>();
        findAll(d, "itemSectionRenderer", sections, 0);
        for (JSONObject sec : sections) {
            if ("comment-item-section".equals(sec.optString("sectionIdentifier", ""))) {
                String[] nx = new String[1];
                walk(sec, new JSONArray(), new JSONArray(), new HashSet<>(), new HashSet<>(), 0, nx);
                if (nx[0] != null) res.put("commentsToken", nx[0]);
            }
        }
        return res;
    }

    static JSONObject commentsPage(String token, String cookie) {
        try {
            if (token == null || token.length() < 10 || token.length() > 8000) return error("Ungültige Fortsetzung");
            if (loggedOut(cookie)) return error("login");
            JSONObject b = baseBody();
            b.put("continuation", token);
            return parseComments(postRaw("next", b, cookie));
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static JSONObject parseComments(String raw) throws Exception {
        JSONObject d = new JSONObject(raw);
        java.util.HashMap<String, JSONObject> ent = new java.util.HashMap<>();
        java.util.List<JSONObject> payloads = new java.util.ArrayList<>();
        findAll(d, "commentEntityPayload", payloads, 0);
        for (JSONObject pl : payloads) {
            JSONObject props = pl.optJSONObject("properties");
            String id = props == null ? "" : props.optString("commentId", "");
            if (!id.isEmpty()) ent.put(id, pl);
        }
        JSONArray items = new JSONArray();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        java.util.List<JSONObject> threads = new java.util.ArrayList<>();
        findAll(d, "commentThreadRenderer", threads, 0);
        for (JSONObject t : threads) {
            JSONObject o = new JSONObject();
            Object cvm = findFirst(t, "commentViewModel", 0);
            String cid = "";
            if (cvm instanceof JSONObject) {
                Object inner = ((JSONObject) cvm).opt("commentViewModel");
                JSONObject src = inner instanceof JSONObject ? (JSONObject) inner : (JSONObject) cvm;
                cid = src.optString("commentId", "");
            }
            JSONObject pl = cid.isEmpty() ? null : ent.get(cid);
            if (pl != null) {
                JSONObject props = pl.optJSONObject("properties");
                JSONObject author = pl.optJSONObject("author");
                JSONObject tb = pl.optJSONObject("toolbar");
                JSONObject content = props == null ? null : props.optJSONObject("content");
                o.put("author", author == null ? "" : author.optString("displayName", ""));
                o.put("text", content == null ? "" : content.optString("content", ""));
                o.put("when", props == null ? "" : props.optString("publishedTime", ""));
                o.put("likes", tb == null ? "" : tb.optString("likeCountNotliked", ""));
            } else {
                Object cr = findFirst(t, "commentRenderer", 0);
                if (!(cr instanceof JSONObject)) continue;
                JSONObject c = (JSONObject) cr;
                o.put("author", text(c.opt("authorText")));
                o.put("text", text(c.opt("contentText")));
                o.put("when", text(c.opt("publishedTimeText")));
                o.put("likes", text(c.opt("voteCount")));
                cid = c.optString("commentId", "");
            }
            if (o.optString("text", "").isEmpty()) continue;
            if (!cid.isEmpty() && !seen.add(cid)) continue;
            items.put(o);
        }
        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("items", items);
        String[] nx = new String[1];
        walk(d, new JSONArray(), new JSONArray(), new HashSet<>(), new HashSet<>(), 0, nx);
        if (nx[0] != null) res.put("next", nx[0]);
        String params = firstMatch(raw, "\"createCommentParams\":\"([^\"]+)\"");
        if (!params.isEmpty()) res.put("params", params);
        return res;
    }

    static JSONObject doLike(String arg, String cookie) {
        try {
            if (loggedOut(cookie)) return error("login");
            JSONObject a = new JSONObject(arg);
            String id = a.optString("id", "");
            if (!PLAYLIST_ID.matcher(id).matches()) return error("Ungültiges Video");
            JSONObject b = baseBody();
            JSONObject target = new JSONObject();
            target.put("videoId", id);
            b.put("target", target);
            postRaw(a.optBoolean("on", true) ? "like/like" : "like/removelike", b, cookie);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            return r;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** Video zu einer Wiedergabeliste hinzufügen ("WL" = Später ansehen). */
    static JSONObject addToPlaylist(String arg, String cookie) {
        try {
            if (loggedOut(cookie)) return error("login");
            JSONObject a = new JSONObject(arg);
            String id = a.optString("id", ""), pl = a.optString("pl", "WL");
            if (!VID.matcher(id).matches()) return error("Ungültiges Video");
            if (!PLAYLIST_ID.matcher(pl).matches()) return error("Ungültige Liste");
            JSONObject b = baseBody();
            b.put("playlistId", pl);
            JSONArray acts = new JSONArray();
            acts.put(new JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", id));
            b.put("actions", acts);
            String raw = postRaw("browse/edit_playlist", b, cookie);
            JSONObject o = new JSONObject(raw);
            String st = o.optString("status", "");
            if (!st.isEmpty() && !st.contains("SUCCEEDED")) return error("YouTube: " + st);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            return r;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static JSONObject doSubscribe(String arg, String cookie) {
        try {
            if (loggedOut(cookie)) return error("login");
            JSONObject a = new JSONObject(arg);
            String id = a.optString("id", "");
            if (!id.startsWith("UC") || id.length() > 40) return error("Kanal nicht gefunden");
            JSONObject b = baseBody();
            b.put("channelIds", new JSONArray().put(id));
            if (a.optBoolean("on", true)) b.put("params", "EgIIAhgA");
            postRaw(a.optBoolean("on", true) ? "subscription/subscribe" : "subscription/unsubscribe", b, cookie);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            return r;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static JSONObject doComment(String arg, String cookie) {
        try {
            if (loggedOut(cookie)) return error("login");
            JSONObject a = new JSONObject(arg);
            String text = a.optString("text", "").trim();
            String params = a.optString("params", "");
            if (text.isEmpty() || text.length() > 10000) return error("Kommentar ist leer");
            if (params.isEmpty()) return error("Kommentieren ist hier gerade nicht möglich");
            JSONObject b = baseBody();
            b.put("createCommentParams", params);
            b.put("commentText", text);
            postRaw("comment/create_comment", b, cookie);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            return r;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static String readAll(InputStream in) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder(1 << 20);
            char[] buf = new char[16384];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        }
    }

    static JSONObject extractInitialData(String html) {
        int i = html.indexOf("var ytInitialData = ");
        if (i < 0) i = html.indexOf("window[\"ytInitialData\"] = ");
        if (i < 0) i = html.indexOf("ytInitialData = ");
        if (i < 0) return null;
        int start = html.indexOf('{', i);
        if (start < 0) return null;
        int end = html.indexOf(";</script>", start);
        if (end < 0) return null;
        try {
            return new JSONObject(html.substring(start, end));
        } catch (Exception e) {
            return null;
        }
    }


    // ---------- Verlauf: Wiedergabe an YouTube melden, Eintrag bei YouTube löschen ----------
    private static final Pattern FB_TOKEN = Pattern.compile("\"feedbackToken\":\"([^\"]+)\"");
    private static final Pattern HIST_WORD = Pattern.compile("(?i)verlauf|history");
    private static final Pattern VID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    /** Sucht im Eintrag den Menüpunkt „Aus dem Wiedergabeverlauf entfernen“ und gibt dessen Token zurück. */
    private static String histToken(Object o, int depth) {
        if (o == null || depth > 40) return "";
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                String r = histToken(a.opt(i), depth + 1);
                if (!r.isEmpty()) return r;
            }
            return "";
        }
        if (!(o instanceof JSONObject)) return "";
        JSONObject j = (JSONObject) o;
        java.util.Iterator<String> it = j.keys();
        while (it.hasNext()) {
            String r = histToken(j.opt(it.next()), depth + 1);
            if (!r.isEmpty()) return r;
        }
        String t = j.toString();
        if (t.length() < 3000 && t.contains("feedbackToken") && HIST_WORD.matcher(t).find()) {
            Matcher m = FB_TOKEN.matcher(t);
            if (m.find()) return m.group(1);
        }
        return "";
    }

    private static void tagFeedback(JSONArray videos, String id, JSONObject node) {
        try {
            if (id == null || id.isEmpty() || videos.length() == 0) return;
            JSONObject v = videos.optJSONObject(videos.length() - 1);
            if (v == null || !id.equals(v.optString("id")) || v.has("fb")) return;
            String tok = histToken(node, 0);
            if (!tok.isEmpty()) v.put("fb", tok);
        } catch (Exception ignored) { }
    }

    static JSONObject removeFromHistory(String token, String cookie) {
        try {
            if (loggedOut(cookie)) return error("login");
            if (token == null || token.length() < 10 || token.length() > 4000) return error("Dieser Eintrag lässt sich nicht löschen");
            JSONObject b = baseBody();
            b.put("feedbackTokens", new JSONArray().put(token));
            b.put("isFeedbackTokenUnencrypted", false);
            b.put("shouldMerge", false);
            String raw = postRaw("feedback", b, cookie);
            if (raw.contains("\"isProcessed\":true") || raw.contains("\"isProcessed\": true")) {
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                return ok;
            }
            return error("YouTube hat das Löschen nicht bestätigt");
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static final java.util.HashMap<String, String[]> TRACK = new java.util.HashMap<>();
    private static final String CPN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    private static String newCpn() {
        java.util.Random r = new java.util.Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) sb.append(CPN_CHARS.charAt(r.nextInt(CPN_CHARS.length())));
        return sb.toString();
    }

    private static int pingUrl(String base, String extra, String cpn, String cookie) throws Exception {
        String u = base + (base.contains("?") ? "&" : "?") + "ver=2&cpn=" + cpn + extra;
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Cookie", cookie);
        c.setRequestProperty("Origin", "https://www.youtube.com");
        c.setRequestProperty("Referer", "https://www.youtube.com/");
        String auth = sapisidHash(cookie);
        if (auth != null) c.setRequestProperty("Authorization", auth);
        c.setRequestProperty("X-Goog-AuthUser", "0");
        int code = c.getResponseCode();
        try { readAll(code >= 400 ? c.getErrorStream() : c.getInputStream()); } catch (Exception ignored) { }
        return code;
    }

    /** Meldet die Wiedergabe wie der YouTube-Player an das Konto: arg = "videoId|sekunden|phase" (phase: start, tick, end). */
    static JSONObject reportWatch(String arg, String cookie) {
        try {
            if (loggedOut(cookie)) return error("login");
            String[] p = (arg == null ? "" : arg).split("\\|");
            if (p.length < 2 || !VID.matcher(p[0]).matches()) return error("Ungültiges Video");
            String id = p[0];
            long pos = 0;
            try { pos = (long) Double.parseDouble(p[1]); } catch (Exception ignored) { }
            String phase = p.length > 2 ? p[2] : "start";
            String[] t;
            synchronized (TRACK) { t = TRACK.get(id); }
            if (t == null || "start".equals(phase)) {
                JSONObject b = baseBody();
                b.put("videoId", id);
                b.put("contentCheckOk", true);
                b.put("racyCheckOk", true);
                JSONObject d = new JSONObject(postRaw("player", b, cookie));
                JSONObject pt = d.optJSONObject("playbackTracking");
                JSONObject pb = pt == null ? null : pt.optJSONObject("videostatsPlaybackUrl");
                JSONObject wt = pt == null ? null : pt.optJSONObject("videostatsWatchtimeUrl");
                if (pb == null || pb.optString("baseUrl", "").isEmpty()) {
                    JSONObject ps = d.optJSONObject("playabilityStatus");
                    return error("YouTube lieferte keine Verlaufs-Adresse" + (ps == null ? "" : " (" + ps.optString("status", "") + ")"));
                }
                t = new String[]{pb.optString("baseUrl"), wt == null ? "" : wt.optString("baseUrl", ""), newCpn()};
                synchronized (TRACK) {
                    if (TRACK.size() > 20) TRACK.clear();
                    TRACK.put(id, t);
                }
                int code = pingUrl(t[0], "&cmt=" + pos + "&st=" + pos + "&et=" + pos, t[2], cookie);
                if (code >= 400) return error("YouTube hat die Wiedergabe nicht angenommen (HTTP " + code + ")");
            }
            if (!t[1].isEmpty()) {
                pingUrl(t[1], "&cmt=" + pos + "&st=0&et=" + pos + "&state=" + ("end".equals(phase) ? "paused" : "playing"), t[2], cookie);
            }
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            return ok;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }


    // ---------- Untertitel (für den eigenen Player): Liste und Inhalt, auch mit automatischer Übersetzung ----------
    static JSONObject capsList(String videoId, String cookie) {
        try {
            if (videoId == null || !VID.matcher(videoId).matches()) return error("Ungültiges Video");
            String last = "keine Untertitel-Daten";
            for (int w = 0; w < 3; w++) {
                try {
                    String raw;
                    int ci = 0;
                    if (w == 0) { raw = NativeAudio.post(videoId, NativeAudio.CLIENTS[1]); ci = 1; }
                    else if (w == 1) { raw = NativeAudio.post(videoId, NativeAudio.CLIENTS[0]); ci = 0; }
                    else {
                        if (loggedOut(cookie)) continue;
                        JSONObject b = baseBody();
                        b.put("videoId", videoId);
                        b.put("contentCheckOk", true);
                        b.put("racyCheckOk", true);
                        raw = postRaw("player", b, cookie);
                        ci = -1;
                    }
                    JSONObject d = new JSONObject(raw);
                    JSONObject cp = d.optJSONObject("captions");
                    JSONObject pr = cp == null ? null : cp.optJSONObject("playerCaptionsTracklistRenderer");
                    JSONArray tr = pr == null ? null : pr.optJSONArray("captionTracks");
                    if (tr == null || tr.length() == 0) { last = "dieses Video hat keine Untertitel"; continue; }
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < tr.length(); i++) {
                        JSONObject t = tr.optJSONObject(i);
                        if (t == null || t.optString("baseUrl", "").isEmpty()) continue;
                        JSONObject o = new JSONObject();
                        o.put("n", text(t.opt("name")));
                        o.put("l", t.optString("languageCode", ""));
                        o.put("k", t.optString("kind", ""));
                        o.put("u", t.optString("baseUrl", ""));
                        o.put("c", ci);
                        out.put(o);
                    }
                    if (out.length() == 0) continue;
                    JSONObject res = new JSONObject();
                    res.put("ok", true);
                    res.put("tracks", out);
                    return res;
                } catch (Exception e) {
                    last = String.valueOf(e.getMessage());
                }
            }
            return error(last);
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** arg = JSON {u: Untertitel-Adresse, tl: Zielsprache oder leer, c: Client}. Liefert Zeilen [startMs, endMs, text]. */
    static JSONObject capsGet(String arg) {
        try {
            JSONObject a = new JSONObject(arg == null ? "{}" : arg);
            String u = a.optString("u", "");
            String tl = a.optString("tl", "");
            int ci = a.optInt("c", -1);
            URL url0 = new URL(u);
            String host = url0.getHost() == null ? "" : url0.getHost();
            if (!(host.equals("www.youtube.com") || host.endsWith(".youtube.com")) || !url0.getPath().startsWith("/api/timedtext")) return error("Ungültige Untertitel-Adresse");
            u = u.replaceAll("&fmt=[^&]*", "");
            u += "&fmt=json3";
            if (!tl.isEmpty() && tl.matches("^[a-zA-Z-]{2,8}$")) u += "&tlang=" + tl;
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", ci >= 0 && ci < NativeAudio.CLIENTS.length ? NativeAudio.CLIENTS[ci][3] : UA);
            c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5");
            int code = c.getResponseCode();
            if (code >= 400) return error("YouTube antwortet nicht (HTTP " + code + ")");
            String body = readAll(c.getInputStream());
            if (body.trim().isEmpty()) return error("YouTube lieferte keinen Untertitel-Text");
            JSONArray ev = new JSONObject(body).optJSONArray("events");
            if (ev == null) return error("Keine Untertitel-Zeilen");
            JSONArray cues = new JSONArray();
            for (int i = 0; i < ev.length() && cues.length() < 6000; i++) {
                JSONObject e = ev.optJSONObject(i);
                if (e == null) continue;
                JSONArray segs = e.optJSONArray("segs");
                if (segs == null) continue;
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < segs.length(); k++) {
                    JSONObject sg = segs.optJSONObject(k);
                    if (sg != null) sb.append(sg.optString("utf8", ""));
                }
                String t = sb.toString().replace("\n", " ").trim();
                if (t.isEmpty()) continue;
                long s0 = e.optLong("tStartMs", 0);
                cues.put(new JSONArray().put(s0).put(s0 + Math.max(500, e.optLong("dDurationMs", 2000))).put(t));
            }
            if (cues.length() == 0) return error("Keine Untertitel-Zeilen");
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("cues", cues);
            return res;
        } catch (Exception e) {
            return error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static JSONObject error(String msg) {
        JSONObject o = new JSONObject();
        try { o.put("error", msg); } catch (Exception ignored) {}
        return o;
    }

    static String text(Object t) {
        if (t == null) return "";
        if (t instanceof String) return (String) t;
        if (t instanceof JSONObject) {
            JSONObject o = (JSONObject) t;
            if (o.has("simpleText")) return o.optString("simpleText", "");
            if (o.has("content") && o.opt("content") instanceof String) return o.optString("content", "");
            JSONArray runs = o.optJSONArray("runs");
            if (runs != null) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < runs.length(); k++) {
                    JSONObject r = runs.optJSONObject(k);
                    if (r != null) sb.append(r.optString("text", ""));
                }
                return sb.toString();
            }
        }
        return "";
    }

    static long durToSec(String s) {
        if (s == null || s.isEmpty()) return 0;
        long total = 0;
        for (String p : s.trim().split(":")) {
            try { total = total * 60 + Long.parseLong(p.trim()); } catch (NumberFormatException e) { return 0; }
        }
        return total;
    }

    /** Sucht in einem Eintrag den Anteil, den man schon gesehen hat (YouTube-Verlauf), in Prozent. */
    private static int findPercent(Object o, int depth) {
        if (o == null || depth > 12) return -1;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            if (j.has("percentDurationWatched")) return j.optInt("percentDurationWatched", -1);
            if (j.has("startPercent")) return j.optInt("startPercent", -1);
            java.util.Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k.equals("menu") || k.equals("serviceEndpoint") || k.equals("navigationEndpoint")) continue;
                int r = findPercent(j.opt(k), depth + 1);
                if (r >= 0) return r;
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                int r = findPercent(a.opt(i), depth + 1);
                if (r >= 0) return r;
            }
        }
        return -1;
    }

    private static void tagProgress(JSONArray videos, String id, JSONObject src) {
        try {
            int p = findPercent(src, 0);
            if (p < 0) return;
            for (int i = videos.length() - 1; i >= 0; i--) {
                JSONObject v = videos.optJSONObject(i);
                if (v != null && id.equals(v.optString("id", ""))) { v.put("pct", p); return; }
            }
        } catch (Exception ignored) { }
    }

    private static void addVideo(JSONArray videos, HashSet<String> seen, String id, String title, String channel,
                                 long dur, String views, String when) throws Exception {
        if (id == null || id.isEmpty() || seen.contains(id)) return;
        seen.add(id);
        JSONObject v = new JSONObject();
        v.put("id", id);
        v.put("title", title);
        v.put("channel", channel);
        v.put("dur", dur);
        v.put("views", views);
        v.put("when", when);
        videos.put(v);
    }

    private static void addPlaylist(JSONArray playlists, HashSet<String> seen, String id, String title, String info) throws Exception {
        if (id == null || id.isEmpty() || seen.contains(id)) return;
        seen.add(id);
        JSONObject p = new JSONObject();
        p.put("id", id);
        p.put("title", title);
        p.put("info", info);
        playlists.put(p);
    }

    private static void walk(Object o, JSONArray videos, JSONArray playlists, HashSet<String> seenV,
                             HashSet<String> seenP, int depth, String[] next) throws Exception {
        if (o == null || depth > 120) return;
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) walk(a.opt(i), videos, playlists, seenV, seenP, depth + 1, next);
            return;
        }
        if (!(o instanceof JSONObject)) return;
        JSONObject obj = (JSONObject) o;

        for (String key : VIDEO_KEYS) {
            JSONObject vr = obj.optJSONObject(key);
            if (vr == null || !vr.has("videoId")) continue;
            String title = text(vr.opt("title"));
            if (title.isEmpty()) title = text(vr.opt("headline"));
            String channel = text(vr.opt("ownerText"));
            if (channel.isEmpty()) channel = text(vr.opt("shortBylineText"));
            if (channel.isEmpty()) channel = text(vr.opt("longBylineText"));
            long dur = vr.has("lengthSeconds") ? vr.optLong("lengthSeconds", 0) : durToSec(text(vr.opt("lengthText")));
            String views = text(vr.opt("viewCountText"));
            if (views.isEmpty()) views = text(vr.opt("shortViewCountText"));
            addVideo(videos, seenV, vr.optString("videoId", ""), title, channel, dur, views, text(vr.opt("publishedTimeText")));
            tagFeedback(videos, vr.optString("videoId", ""), vr);
            tagProgress(videos, vr.optString("videoId", ""), vr);
        }

        JSONObject l = obj.optJSONObject("lockupViewModel");
        if (l != null && l.has("contentId")) {
            String type = l.optString("contentType", "");
            String id = l.optString("contentId", "");
            JSONObject md = l.optJSONObject("metadata");
            JSONObject lm = md == null ? null : md.optJSONObject("lockupMetadataViewModel");
            String title = lm == null ? "" : text(lm.opt("title"));
            String channel = "", views = "", when = "";
            if (lm != null) {
                JSONObject m2 = lm.optJSONObject("metadata");
                JSONObject cm = m2 == null ? null : m2.optJSONObject("contentMetadataViewModel");
                JSONArray rows = cm == null ? null : cm.optJSONArray("metadataRows");
                if (rows != null) {
                    java.util.ArrayList<String> parts = new java.util.ArrayList<>();
                    for (int r = 0; r < rows.length(); r++) {
                        JSONObject row = rows.optJSONObject(r);
                        JSONArray mp = row == null ? null : row.optJSONArray("metadataParts");
                        if (mp == null) continue;
                        for (int k = 0; k < mp.length(); k++) {
                            JSONObject part = mp.optJSONObject(k);
                            if (part != null) parts.add(text(part.opt("text")));
                        }
                    }
                    if (parts.size() > 0) channel = parts.get(0);
                    if (parts.size() > 1) views = parts.get(1);
                    if (parts.size() > 2) when = parts.get(2);
                }
            }
            if (type.contains("VIDEO")) {
                long dur = 0;
                JSONObject img = l.optJSONObject("contentImage");
                if (img != null) {
                    Matcher m = DURATION.matcher(img.toString());
                    if (m.find()) dur = durToSec(m.group(1));
                }
                addVideo(videos, seenV, id, title, channel, dur, views, when);
                tagFeedback(videos, id, l);
                tagProgress(videos, id, l);
            } else if (type.contains("PLAYLIST") || type.contains("PODCAST")) {
                String info = channel + (views.isEmpty() ? "" : " · " + views);
                addPlaylist(playlists, seenP, id, title, info);
            }
        }

        for (String key : PLAYLIST_KEYS) {
            JSONObject pr = obj.optJSONObject(key);
            if (pr == null || !pr.has("playlistId")) continue;
            String info = text(pr.opt("videoCountText"));
            if (info.isEmpty()) info = text(pr.opt("videoCountShortText"));
            addPlaylist(playlists, seenP, pr.optString("playlistId", ""), text(pr.opt("title")), info);
        }

        JSONObject cir = obj.optJSONObject("continuationItemRenderer");
        if (cir != null) {
            JSONObject ep = cir.optJSONObject("continuationEndpoint");
            JSONObject cc = ep == null ? null : ep.optJSONObject("continuationCommand");
            if (cc == null && ep != null) {
                JSONArray cmds = null;
                JSONObject ce = ep.optJSONObject("commandExecutorCommand");
                if (ce != null) cmds = ce.optJSONArray("commands");
                if (cmds != null) {
                    for (int q = 0; q < cmds.length(); q++) {
                        JSONObject cmd = cmds.optJSONObject(q);
                        if (cmd != null && cmd.optJSONObject("continuationCommand") != null) cc = cmd.optJSONObject("continuationCommand");
                    }
                }
            }
            if (cc != null && !cc.optString("token", "").isEmpty()) next[0] = cc.optString("token");
        }

        java.util.Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object child = obj.opt(k);
            if (child instanceof JSONObject || child instanceof JSONArray) walk(child, videos, playlists, seenV, seenP, depth + 1, next);
        }
    }
}
