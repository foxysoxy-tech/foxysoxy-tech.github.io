import os,re,sys,shutil
J='android/app/src/main/java/com/foxysoxy/bravetube/'
BT=os.path.dirname(os.path.abspath(__file__))
def rd(p): return open(p,encoding='utf-8').read()
def wr(p,s): open(p,'w',encoding='utf-8').write(s)

# 0) Neue Fassungen ueber den aus build-app.yml entpackten Baum kopieren.
#    Erst danach kommen die Testhaken, damit sie auf die neuen Dateien greifen.
NEU=['NativeAudio.java','MainActivity.java','YtFetcher.java']
for d in NEU:
    q=os.path.join(BT,d)
    assert os.path.isfile(q), 'fehlt in .github/bt/: '+d
    assert os.path.isfile(J+d), 'Baum nicht entpackt, fehlt: '+J+d
    shutil.copyfile(q,J+d)
    assert rd(J+d)==rd(q), 'Kopie weicht ab: '+d
# Belegen, dass wirklich die neue Fassung im Baum liegt (sonst liefe der Test auf dem alten Stand)
_n=rd(J+'NativeAudio.java')
for muster,anz in [('static org.json.JSONObject streamJson(String videoId, boolean mitSpeicher) {',1),
                   ('private static final int PAR = 2;',1),
                   ('private static final int CACHE_MAX = 40;',1),
                   ('static int opensOnce(',1),
                   ('static boolean opensFar(',1),
                   ('shoot(vid, idx, vd, potPlay0, potGvs0)',1),
                   ('shoot(videoId, idx, null, null, null)',1),
                   ('shoot(videoId, idx, vd, potPlay, potGvs)',1),
                   ('mintLimited(vd)',3),
                   ('streamJson(String videoId, boolean mitSpeicher, boolean tokenErzwingen)',1)]:
    assert _n.count(muster)==anz, 'NativeAudio: %r %d Treffer, erwartet %d'%(muster,_n.count(muster),anz)
assert _n.count('android.util.Log.i("BTPOT"')>=5, 'NativeAudio: zu wenige BTPOT-Meldungen'
assert _n.count('android.util.Log.i("BTPERF"')>=5, 'NativeAudio: zu wenige BTPERF-Meldungen'
_m=rd(J+'MainActivity.java')
assert _m.count('private final ExecutorService streamEx = Executors.newSingleThreadExecutor();')==1, 'MainActivity: streamEx fehlt'
assert _m.count('("range".equals(kind) ? rangeEx : "stream".equals(kind) ? streamEx : bg).execute(')==1, 'MainActivity: Verteilung auf streamEx fehlt'
assert rd(J+'YtFetcher.java').count('NativeAudio.streamJson(videoId, false);')==1, 'YtFetcher: Diagnose umgeht den Zwischenspeicher nicht'
print('neue Fassungen kopiert: '+', '.join(NEU))

# MainActivity
p=J+'MainActivity.java'
s=rd(p)

# 1) Dateien mit Bild+Ton in einer Datei (itag 18, 22 ...) laden ohne Proxy direkt
if 'isMuxedItag' not in s:
    a='&& !NativeAudio.streamUa.isEmpty() && (ref == null'
    assert s.count(a)==1, 'Stelle 1 nicht gefunden'
    s=s.replace(a,'&& !NativeAudio.streamUa.isEmpty() && !isMuxedItag(u.getQueryParameter("itag")) && (ref == null')
    i=s.rstrip().rfind('}')
    s=s[:i]+'''
    static boolean isMuxedItag(String t) {
        return "18".equals(t) || "22".equals(t) || "37".equals(t) || "38".equals(t) || "59".equals(t);
    }
}
'''

# 2) Selbsttest (nur mit Intent-Extra "selftest", sonst ohne Wirkung)
if 'selfTest(' not in s:
    k='        web.loadUrl(last);\n'
    assert s.count(k)==1, 'Stelle 2 nicht gefunden'
    s=s.replace(k,'        if (getIntent() != null && getIntent().getStringExtra("testurl") != null) NativeAudio.testUrl = getIntent().getStringExtra("testurl");\n        web.loadUrl(getIntent() != null && getIntent().getStringExtra("selftest") != null ? SITE + "BraveTube3.37.html" : last);\n'+'        if (getIntent() != null && getIntent().getStringExtra("selftest") != null) selfTest(getIntent().getStringExtra("selftest"));\n'+'        if (getIntent() != null && getIntent().getStringExtra("potest") != null) poTestRun(getIntent().getStringExtra("potest"));\n')
    i=s.rstrip().rfind('}')
    s=s[:i]+'''
    // Phase 3: echtes YouTube. Prueft, ob ein PO-Token erzeugt werden kann und ob die
    // getrennten Spuren damit weit hinten lesbar sind. Laeuft ohne die Seite, rein nativ.
    private void poTestRun(final String id) {
        bg.execute(() -> {
            android.util.Log.i("BTPOT", "start video=" + id);
            for (String probe : new String[]{"https://www.google.com/generate_204", "https://www.youtube.com/", "https://www.youtube.com/youtubei/v1/player?key=x"}) {
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(probe).openConnection();
                    c.setConnectTimeout(12000); c.setReadTimeout(12000); c.setInstanceFollowRedirects(false);
                    android.util.Log.i("BTPOT", "netz " + probe + " -> " + c.getResponseCode());
                    c.disconnect();
                } catch (Throwable t) { android.util.Log.i("BTPOT", "netz " + probe + " -> FEHLER " + t); }
            }
            try {
                org.json.JSONObject s1 = NativeAudio.streamJson(id);
                android.util.Log.i("BTPOT", "stream ohne Token: ok=" + s1.optBoolean("ok") + " client=" + s1.optString("client", "-")
                        + " getrennteSpuren=" + s1.has("ad") + " eineDatei=" + s1.has("url") + " fehler=" + s1.optString("error", "-"));
            } catch (Throwable t) { android.util.Log.i("BTPOT", "stream FEHLER " + t); }
            try {
                org.json.JSONObject r = YtFetcher.potest(id, "");
                String sum = r.optString("summary", "");
                if (sum.isEmpty()) sum = r.toString();
                for (int i = 0; i < sum.length(); i += 600)
                    android.util.Log.i("BTPOT", "potest[" + (i / 600) + "] " + sum.substring(i, Math.min(sum.length(), i + 600)));
            } catch (Throwable t) { android.util.Log.i("BTPOT", "potest FEHLER " + t); }
            android.util.Log.i("BTPOT", "fertig");
        });
    }

    private void jsLog(final String tag, final String js) {
        ui.post(() -> web.evaluateJavascript(js, r -> android.util.Log.i("BTTEST", tag + ": " + r)));
    }

    private void selfTest(final String id) {
        final String probe = "(function(){var v=document.getElementById('ownV');var o={};try{o.am=String(typeof appMode!=='undefined'&&appMode);o.cur=(typeof cur!=='undefined'&&cur)?cur.id:null;o.own=(typeof own!=='undefined')?{on:own.on,w:own.waiting,bad:own.bad,nerr:own.nerr,fmt:own.fmt,cl:own.client,q:own.q,retry:own.retry}:null;var tt=document.getElementById('toast');o.toast=tt?tt.textContent.slice(0,200):null;var w=document.getElementById('why');o.why=w?w.textContent.slice(0,200):null;o.url=location.href.slice(0,60)}catch(e){o.ex=String(e)}if(v){o.t=v.currentTime;o.d=v.duration;o.rs=v.readyState;o.vw=v.videoWidth;o.sk=v.seeking;o.bf=v.buffered.length?v.buffered.end(v.buffered.length-1):0;o.p=v.paused;o.e=v.error?v.error.code+':'+(v.error.message||''):null;o.s=(v.currentSrc||'').slice(0,50)}else o.v='kein ownV';return JSON.stringify(o)})()";
        final String seek60 = "(function(){var v=document.getElementById('ownV');if(v&&v.duration>0){v.currentTime=v.duration*0.6}return 'seek60'})()";
        final String seek10 = "(function(){var v=document.getElementById('ownV');if(v&&v.duration>0){v.currentTime=v.duration*0.1}return 'seek10'})()";
        pProbe = probe; pSeek60 = seek60; pSeek10 = seek10;
        selfTestStart(id, 0);
    }

    private String pProbe, pSeek60, pSeek10;

    /** Erst starten, wenn die Seite wirklich geladen ist; sonst bis zu fuenfmal neu laden. */
    private void selfTestStart(final String id, final int versuch) {
        ui.postDelayed(() -> web.evaluateJavascript(
                "(function(){try{return (typeof play==='function'&&document.getElementById('ownV'))?'bereit':('wartet '+location.href.slice(0,40))}catch(e){return 'wartet '+e}})()",
                r -> {
                    android.util.Log.i("BTTEST", "bereit" + versuch + ": " + r);
                    if (r != null && r.contains("bereit")) {
                        jsLog("start", "(function(){try{S.weg='eigen';store.set('bt_set',S);play({id:'" + id + "',title:'selftest'});return 'play ok (eigener Player erzwungen)'}catch(e){return 'play fehler '+e}})()");
                        selfTestProbes();
                    } else if (versuch < 5) {
                        if (versuch >= 1) web.loadUrl(SITE + "BraveTube3.37.html");
                        selfTestStart(id, versuch + 1);
                    } else {
                        android.util.Log.i("BTTEST", "start: Seite nicht geladen");
                        selfTestProbes();
                    }
                }), versuch == 0 ? 15000 : 7000);
    }

    private void selfTestProbes() {
        ui.postDelayed(() -> jsLog("t1", pProbe), 20000);
        ui.postDelayed(() -> jsLog("seek1", pSeek60), 21000);
        ui.postDelayed(() -> jsLog("t2", pProbe), 30000);
        ui.postDelayed(() -> jsLog("seek2", pSeek10), 31000);
        ui.postDelayed(() -> jsLog("t3", pProbe), 40000);
        ui.postDelayed(() -> android.util.Log.i("BTTEST", "proxy: " + android.text.TextUtils.htmlEncode(StreamProxy.last) + " n=" + StreamProxy.count), 41000);
    }
}
'''
wr(p,s)

# NativeAudio: Testadresse statt YouTube (nur gesetzt, wenn der Selbsttest sie per Intent mitgibt)
# Angepasst an die neue Struktur: streamJson(videoId) ist nur noch der Umweg auf
# streamJson(videoId, mitSpeicher). Die Testzweige muessen an den Anfang des try-Blocks der
# zweistelligen Fassung, also VOR Zwischenspeicher und VOR dem Holen der Besucherkennung.
p=J+'NativeAudio.java'
n=rd(p)
if 'testUrl' not in n:
    f='    static org.json.JSONObject streamJson(String videoId) { return streamJson(videoId, true, false, null); }\n'
    assert n.count(f)==1, 'Stelle 3a nicht gefunden'
    n=n.replace(f,'    static volatile String testUrl = null;\n\n'+f)
    k='    static org.json.JSONObject streamJson(String videoId, boolean mitSpeicher, boolean tokenErzwingen, String skip) {\n        long t00 = System.currentTimeMillis();\n        org.json.JSONObject out = new org.json.JSONObject();\n        try {\n'
    assert n.count(k)==1, 'Stelle 3b nicht gefunden'
    n=n.replace(k,k+'            android.util.Log.i("BTPERF", "Testzweig: testUrl=" + testUrl + " mitSpeicher=" + mitSpeicher + " skip=" + skip); if ("AD".equals(testUrl)) { java.net.HttpURLConnection hc = (java.net.HttpURLConnection) new java.net.URL("https://foxysoxy-tech.github.io/bt-test/ad.json").openConnection(); java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); java.io.InputStream is = hc.getInputStream(); byte[] bf = new byte[8192]; int rn; while ((rn = is.read(bf)) > 0) bo.write(bf, 0, rn); is.close(); String js = bo.toString("UTF-8").replace("itag=137", "itag=137&pot=t").replace("itag=140", "itag=140&pot=t"); out.put("ok", true); out.put("ad", new org.json.JSONObject(js)); out.put("client", "TEST (getrennte Spuren)"); streamUa = "BraveTube-Test"; return out; }\n            if (testUrl != null) { out.put("ok", true); out.put("url", testUrl); out.put("client", "TEST (nur Bild+Ton in einer Datei)"); streamUa = "BraveTube-Test"; return out; }\n')
    assert n.count('static volatile String testUrl = null;')==1, 'Stelle 3: Feld nicht angelegt'
    assert n.count('if (testUrl != null) { out.put("ok", true); out.put("url", testUrl);')==1, 'Stelle 3: Testzweig nicht gesetzt'
    assert n.count('if ("AD".equals(testUrl))')==1, 'Stelle 3: AD-Zweig nicht gesetzt'
    wr(p,n)

# StreamProxy: im Testmodus zeigt test.googlevideo.com auf das Testvideo auf der GitHub-Seite
p=J+'StreamProxy.java'
n=rd(p)
if 'testMap(' not in n:
    for sig in ['static WebResourceResponse fetch(String url, Map<String, String> reqHeaders, String ua) {\n',
                'private static HttpURLConnection open(String url, String ua, long a, long b) throws IOException {\n',
                'static WebResourceResponse fetchSingle(String url, Map<String, String> reqHeaders, String ua) {\n']:
        assert n.count(sig)==1, 'StreamProxy: '+sig[:40]
        n=n.replace(sig,sig+'        url = testMap(url);\n')
    k='    static volatile String last = "noch nichts geladen";\n'
    assert n.count(k)==1, 'StreamProxy: last nicht gefunden'
    n=n.replace(k,k+'''
    static String testMap(String url) {
        if (NativeAudio.testUrl != null && url != null && url.startsWith("https://test.googlevideo.com/"))
            return url.contains("/bt-v") ? "https://foxysoxy-tech.github.io/bt-test/v.mp4" : url.contains("/bt-a") ? "https://foxysoxy-tech.github.io/bt-test/a.mp4" : "https://foxysoxy-tech.github.io/bt-test/test.mp4";
        return url;
    }
''')
    wr(p,n)
# YtFetcher.rangeFetch: Testadresse umbiegen
p=J+'YtFetcher.java'
n=rd(p)
if 'testMap(' not in n:
    k='            c = (HttpURLConnection) new URL(url).openConnection();\n            c.setRequestMethod("GET");\n            c.setConnectTimeout(12000);\n'
    assert n.count(k)==1, 'YtFetcher: Stelle nicht gefunden'
    n=n.replace(k,'            url = StreamProxy.testMap(url);\n'+k)
    wr(p,n)

# Schlusskontrolle: Testhaken UND neue Logik muessen gemeinsam im Baum stehen
ma,na,sp,yf=rd(J+'MainActivity.java'),rd(J+'NativeAudio.java'),rd(J+'StreamProxy.java'),rd(J+'YtFetcher.java')
for datei,muster,txt,anz in [
    ('MainActivity','isMuxedItag',ma,2),
    ('MainActivity','static boolean isMuxedItag(String t) {',ma,1),
    ('MainActivity','private void selfTest(final String id) {',ma,1),
    ('MainActivity','private void selfTestStart(final String id, final int versuch) {',ma,1),
    ('MainActivity','private void selfTestProbes() {',ma,1),
    ('MainActivity','private void poTestRun(final String id) {',ma,1),
    ('MainActivity','getStringExtra("testurl")',ma,2),
    ('MainActivity','getStringExtra("selftest")',ma,3),
    ('MainActivity','getStringExtra("potest")',ma,2),
    ('MainActivity','SITE + "BraveTube3.37.html"',ma,2),
    ('MainActivity','streamEx',ma,2),
    ('NativeAudio','static volatile String testUrl = null;',na,1),
    ('NativeAudio','if ("AD".equals(testUrl))',na,1),
    ('NativeAudio','streamJson(String videoId, boolean mitSpeicher)',na,1),
    ('NativeAudio','private static final int PAR = 2;',na,1),
    ('NativeAudio','mintLimited(vd)',na,3),
    ('StreamProxy','url = testMap(url);',sp,3),
    ('StreamProxy','static String testMap(String url) {',sp,1),
    ('YtFetcher','url = StreamProxy.testMap(url);',yf,1),
    ('YtFetcher','NativeAudio.streamJson(videoId, false);',yf,1)]:
    got=txt.count(muster)
    assert got==anz, 'Schlusskontrolle %s: %r %d Treffer, erwartet %d'%(datei,muster,got,anz)
# Der Testzweig muss VOR dem Zwischenspeicher und VOR der Besucherkennung stehen
i_test=na.index('if (testUrl != null) { out.put("ok", true); out.put("url", testUrl);')
assert i_test < na.index('Entry hit = cacheGet(videoId);'), 'Testzweig steht hinter dem Zwischenspeicher'
assert i_test < na.index('final String vd = sessionVd();'), 'Testzweig steht hinter der Besucherkennung'
print('gepatcht')
