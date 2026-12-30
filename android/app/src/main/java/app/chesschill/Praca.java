package app.chesschill;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Vyhodnotenie hier v sluzbe (krok 11c2, 21.12.2026). Stranka posle hry (pozicie a zahrane
 * tahy), tu sa na najviac 3 natívnych motoroch spocitaju SUROVE cisla - rovnake hladania, ake
 * robi stranka (predpocitajHru): najlepsi tah (N), pozicia po zahranom tahu (n), po najlepsom
 * (b), druhy najlepsi tah (s) a pozicia po nom (t). Pri tahu, ktory moze byt nepresnost, chyba
 * alebo Skvely (klucovy - vyber je zamerne sirsi nez na stranke), aj predlzenie linii (c) ako
 * predlzPv na stranke. Posudok, kategorie aj vety robi stranka - vsetky cisla uz najde hotove,
 * takze 100 % v oznameni aj v appke znamena naozaj spocitane.
 *
 * Po vyhodnoteni sa z chyb hraca rovno pripravia aj cisla pre ulohy z vlastnych hier (krok 11c5,
 * trieda Riesenie) - zaznamy v mape `ulohy` s id "u:" + id hry. Vyhodnotenie hier ma prednost.
 *
 * Stranka sa na stav a vysledky PYTA (#SLUZBA_STAV), sluzba jej sama nic neposiela - ked ju
 * Chrome v pozadi zmrazi, spravy sa nehromadia. Vysledky sa hned zapisuju do suboru vo
 * vnutornom ulozisku appky; zmaze sa, ked si stranka vsetky hry prevezme (#SLUZBA_PREVZATE).
 */
final class Praca {
    private static final String TAG = Spustac.TAG;
    // 3, nie 4 (22.12.2026, rozhodnutie pouzivatela): styri motory obsadili vsetky rychle jadra
    // a telefon sa sekal (trhnute snimky 10 % -> 4,5 %), vypocet je dlhsi len o 10 %
    private static final int MOTOROV = Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors()));
    private static final int UZLY_N = 1000000, UZLY_P = 300000;     // UZLY_NAJLEPSI, UZLY_POZICIA
    private static final int DAVKA = 150;                            // vysledkov v jednej odpovedi
    private static final int LINIA_ZACIATOK = 12, LINIA = 14, LINIA_KROKOV = 8;   // VYHODNOTENIE_PV, POKR_PREDLZ

    /** Predlzovana linia: tahy od `fen`; prvych `pred` do dlzky nepatri (zahrany tah). */
    private static final class Linia {
        String fen; int pred, krok;
        final List<String> tahy = new ArrayList<>();
    }

    private static final class Uloha {
        final Hra h; final int i; final char d; final String fen, tah, len; final long por;
        Linia linia;
        Uloha(Hra h, int i, char d, String fen, String tah, String len, long por) {
            this.h = h; this.i = i; this.d = d; this.fen = fen; this.tah = tah; this.len = len; this.por = por;
        }
    }

    private static final class Hra {
        String id, text, koniec;
        String nazov = "", koniecN = "";         // druhy riadok oznamenia, sablona "Vyhodnotené hry: {n}."
        JSONObject hlava;                       // id, c, zo, hr, text, koniec, nazov, koniecN, spolu - aj v subore
        int spolu, hotove, bezi;
        JSONArray polt;
        int[] zvysok;                           // nedokoncene vypocty poltahu
        Vys[][] vys;                            // poltah -> N, n, b, s, t
        boolean[] linie;                        // linie poltahu uz zaradene (alebo netreba)
        final PriorityQueue<Uloha> rad = new PriorityQueue<>(
                (a, b) -> a.i != b.i ? Integer.compare(a.i, b.i) : Long.compare(a.por, b.por));
        boolean hotova, prerusena, zrusena;
        long pos;                               // poradie posledneho vysledku
        // ----- ulohy z chyb (krok 11c5) -----
        String textU = "";                      // text oznamenia, kym sa pocitaju ulohy
        JSONArray uz;                           // chyby, ktorych cisla stranka uz ma (v `polt` nie su)
        Map<String, Vys> pamat;                 // hladania ulohy: druh|fen|tahy -> vysledok
        final ArrayDeque<String> starty = new ArrayDeque<>();
        final Map<String, Integer> zlyhali = new HashMap<>();
    }
    private static final Vys PRAZDNY = new Vys();                 // mat alebo pat
    private static final class Ustup extends Exception { }        // uloha pocka (vyhodnotenie, menej motorov)

    private static Context app;
    private static File subor;
    private static final Map<String, Hra> hry = new LinkedHashMap<>();
    private static final Map<String, Hra> ulohy = new LinkedHashMap<>();
    // nizsia prednost motorov, aby sa telefon pri vypocte nesekal (22.12.2026)
    private static final int PREDNOST = 5;
    private static volatile int prednost = PREDNOST;
    private static final List<JSONObject> vysledky = new ArrayList<>();
    private static long seq, poradie;
    private static final Robotnik[] robotnici = new Robotnik[MOTOROV];
    private static int limit = MOTOROV;
    private static long poslednyDotaz;          // kedy sa stranka naposledy pytala
    private static String otvor;                // co ma stranka otvorit po tuknuti na oznamenie o konci
    private static Hra poslednaHotova;          // pre oznamenie o konci
    private static final Handler hlavny = new Handler(Looper.getMainLooper());

    private Praca() { }

    static synchronized void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        subor = new File(app.getFilesDir(), "vyhodnotenie.jsonl");
        // poradia vysledkov nikdy neklesnu, ani po zmazani suboru (stranka si pamata posledne)
        seq = System.currentTimeMillis();
        nacitaj();
    }

    // ---------------- spravy od stranky ----------------

    /** Vrati odpoved pre stranku, alebo null. */
    static String prikaz(String sprava) {
        int nl = sprava.indexOf('\n');
        String prvy = nl < 0 ? sprava : sprava.substring(0, nl);
        int m = prvy.indexOf(' ');
        String co = m < 0 ? prvy : prvy.substring(0, m);
        String arg = m < 0 ? "" : prvy.substring(m + 1).trim();
        try {
            switch (co) {
                case "#SLUZBA_STAV": return stav(arg.isEmpty() ? 0 : Long.parseLong(arg));
                case "#SLUZBA_HRA": return pridaj(new JSONObject(sprava.substring(nl + 1)));
                case "#SLUZBA_ULOHY": return pridajUlohy(new JSONObject(sprava.substring(nl + 1)));
                case "#SLUZBA_PREVZATE": odober(arg); return null;
                case "#SLUZBA_ZRUS": odober(arg); return null;
                case "#SLUZBA_MOTORY": nastavLimit(Integer.parseInt(arg)); return null;
                default: return null;
            }
        } catch (Exception e) {
            Log.e(TAG, "prikaz sluzby " + co, e);
            return "#SLUZBA_CHYBA " + e;
        }
    }

    private static synchronized String pridaj(JSONObject j) throws JSONException {
        String id = j.getString("id");
        odober(id);
        final Hra h = new Hra();
        h.id = id;
        h.text = j.getString("text");
        h.koniec = j.getString("koniec");
        h.nazov = j.optString("nazov");
        h.koniecN = j.optString("koniecN");
        h.textU = j.optString("textU");
        h.uz = j.optJSONArray("uz");
        prednost = j.optInt("prednost", PREDNOST);      // ine len pri merani
        h.polt = j.getJSONArray("polt");
        h.spolu = j.getInt("spolu");
        h.hotove = h.spolu - h.polt.length();     // ostatne poltahy ma stranka v pamati
        h.zvysok = new int[h.polt.length()];
        h.vys = new Vys[h.polt.length()][5];
        h.linie = new boolean[h.polt.length()];
        h.hlava = new JSONObject().put("id", id).put("c", j.optInt("c")).put("zo", j.optInt("zo"))
                .put("hr", j.optInt("hr")).put("text", h.text).put("koniec", h.koniec).put("spolu", h.spolu)
                .put("nazov", h.nazov).put("koniecN", h.koniecN);
        for (int i = 0; i < h.polt.length(); i++) {
            JSONObject p = h.polt.getJSONObject(i);
            String fen = p.getString("f"), naj = p.optString("n", "");
            // co uz stranka pozna: { "N": "cp 12|e2e4 e7e5 …", … }
            JSONObject k = p.optJSONObject("k");
            if (k != null) for (Iterator<String> it = k.keys(); it.hasNext(); ) {
                String d = it.next();
                h.vys[i][DRUHY.indexOf(d)] = zText(k.getString(d));
            }
            if (h.vys[i][N] != null) h.vys[i][N].naj = naj;
            if (naj.isEmpty()) zarad(h, i, 'N', fen, null, null);
            else {
                if (p.optInt("q") == 1) zarad(h, i, 'b', fen, naj, null);
                if (p.has("l")) zaradDruhy(h, i, fen, naj, p.getString("l"));
            }
            if (p.has("p")) zarad(h, i, 'n', p.getString("p"), null, null);
            if (h.zvysok[i] == 0) zaradLinie(h, i);
            if (h.zvysok[i] == 0) h.hotove++;
        }
        hry.put(id, h);
        zapis("H", h.hlava.toString());
        if (h.hotove >= h.spolu) dokonci(h);
        String v = Sluzba.spusti(app, text(h), h.nazov, j.optString("kanal", "Chess Chill"));
        Log.i(TAG, "sluzba: hra " + id + ", poltahov " + h.polt.length() + " / " + h.spolu + ", " + v);
        rozbehni();
        return "ok".equals(v) ? null : "#INFO sluzba v popredi sa nespustila: " + v;
    }

    private static void rozbehni() {
        for (int i = 0; i < MOTOROV; i++) {
            if (robotnici[i] == null) { robotnici[i] = new Robotnik(i); robotnici[i].start(); }
        }
        Praca.class.notifyAll();
    }

    // ---------------- ulohy z chyb (krok 11c5) ----------------

    /** Ulohy uz vyhodnotenej hry: { id: "u:…", nazov, text, kanal, starty: [{ f, n, N, b }] }. */
    private static synchronized String pridajUlohy(JSONObject j) throws JSONException {
        Hra u = zalozUlohy(j.getString("id"), j.getString("text"), j.optString("nazov"));
        prednost = j.optInt("prednost", PREDNOST);
        JSONArray s = j.getJSONArray("starty");
        for (int i = 0; i < s.length(); i++) start(u, s.getJSONObject(i));
        zaciniUlohy(u);
        if (u.hotova) return null;
        String v = Sluzba.spusti(app, u.text, u.nazov, j.optString("kanal", "Chess Chill"));
        Log.i(TAG, "sluzba: ulohy " + u.id + ", chyb " + u.spolu + ", " + v);
        rozbehni();
        return "ok".equals(v) ? null : "#INFO sluzba v popredi sa nespustila: " + v;
    }

    /** Novy zaznam; co uz bolo spocitane (aj pred ukoncenim procesu), zostava. */
    private static Hra zalozUlohy(String id, String text, String nazov) throws JSONException {
        Hra u = new Hra(), stare = ulohy.get(id);
        u.id = id;
        u.text = text;
        u.nazov = nazov;
        u.hlava = new JSONObject().put("id", id).put("text", text).put("nazov", nazov);
        u.pamat = stare != null ? stare.pamat : Collections.synchronizedMap(new HashMap<>());
        if (stare != null) {
            u.pos = stare.pos;
            stare.zrusena = true;
            stare.starty.clear();
        }
        return u;
    }

    /** Pozicia pred chybou aj so znamymi cislami: N = najlepsi tah, b = pozicia po nom. */
    private static void start(Hra u, JSONObject p) throws JSONException {
        String f = p.getString("f"), naj = p.optString("n");
        if (u.starty.contains(f)) return;
        u.starty.add(f);
        if (naj.isEmpty() || !p.has("N")) return;
        Vys n = zText(p.getString("N"));
        n.naj = naj;
        u.pamat.put(klucUlohy('N', f, ""), n);
        if (p.has("b") && p.getString("b").indexOf('|') < p.getString("b").length() - 1) {
            Vys b = zText(p.getString("b"));
            b.naj = p.optString("bn", b.pv[0]);
            u.pamat.put(klucUlohy('n', f, naj), b);
        }
    }

    private static String klucUlohy(char d, String fen, String tahy) { return d + "|" + fen + "|" + tahy; }

    private static void zaciniUlohy(Hra u) {
        u.spolu = u.starty.size();
        ulohy.put(u.id, u);
        zapis("U", u.hlava.toString());
        if (u.spolu == 0) { u.hotova = true; zapis("D", u.id + "\t" + u.pos); }
    }

    /** Hra je spocitana: jej chyby (sirsi vyber - o kategorii rozhoduje stranka) idu na ulohy. */
    private static void ulohyZHry(Hra h) {
        if (h.textU.isEmpty()) return;
        try {
            Hra u = zalozUlohy("u:" + h.id, h.textU, h.nazov);
            for (int i = 0; h.uz != null && i < h.uz.length(); i++) start(u, h.uz.getJSONObject(i));
            for (int i = 0; i < h.polt.length(); i++) {
                JSONObject p = h.polt.getJSONObject(i);
                Vys[] v = h.vys[i];
                if (p.optInt("o") != 1 || v[N] == null || v[PO] == null || v[N].naj.isEmpty()
                        || v[N].naj.equals(p.getString("u")) || !Riesenie.mozeBytChyba(v[N], v[PO], v[NAJ])) continue;
                String f = p.getString("f");
                start(u, new JSONObject().put("f", f));
                u.pamat.put(klucUlohy('N', f, ""), v[N]);
                if (v[NAJ] != null && !v[NAJ].naj.isEmpty()) u.pamat.put(klucUlohy('n', f, v[N].naj), v[NAJ]);
            }
            if (u.starty.isEmpty() && !ulohy.containsKey(u.id)) return;
            zaciniUlohy(u);
            Log.i(TAG, "sluzba: ulohy " + u.id + ", chyb " + u.spolu);
        } catch (JSONException e) { Log.e(TAG, "ulohy z hry", e); }
    }

    /** Ma robotnik ulohu odlozit? Prednost maju hry na vyhodnotenie; pocas hrania bezia len 2 motory. */
    private static synchronized boolean maUstupit(Robotnik r) {
        if (r.idx >= limit) return true;
        for (Hra h : hry.values()) if (!h.hotova && !h.prerusena && !h.rad.isEmpty()) return true;
        return false;
    }

    private static synchronized void vysledokUlohy(Uloha u, JSONObject v) throws Exception {
        if (u.h.zrusena) throw new Ustup();
        Vys y = PRAZDNY;
        if (v.has("r")) {
            v.put("q", ++seq).put("h", u.h.id).put("d", String.valueOf(u.d)).put("f", u.fen);
            if (u.tah != null) v.put("m", u.tah);
            vysledky.add(v);
            u.h.pos = seq;
            zapis("R", v.toString());
            y = zRiadku(v);
        }
        u.h.pamat.put(klucUlohy(u.d, u.fen, u.tah == null ? "" : u.tah), y);
    }

    private static synchronized void hotovaUloha(Robotnik r, Uloha u, boolean ok, boolean chyba) {
        r.teraz = null;
        Hra h = u.h;
        h.bezi--;
        if (!h.zrusena) {
            // po druhom zlyhani motora ulohu dopocita stranka
            if (chyba && h.zlyhali.merge(u.fen, 1, Integer::sum) >= 2) ok = true;
            if (!ok) h.starty.addFirst(u.fen);
            else if (++h.hotove >= h.spolu) {
                h.hotova = true;
                zapis("D", h.id + "\t" + h.pos);
                Log.i(TAG, "sluzba: " + h.id + " spocitane");
            }
        }
        Praca.class.notifyAll();
    }

    private static void zarad(Hra h, int i, char d, String fen, String tah, String len) {
        h.rad.add(new Uloha(h, i, d, fen, tah, len, poradie++));
        h.zvysok[i]++;
    }

    private static void zaradDruhy(Hra h, int i, String fen, String naj, String legalne) {
        StringBuilder s = new StringBuilder();
        for (String t : legalne.split(" ")) if (!t.equals(naj)) s.append(' ').append(t);
        if (s.length() > 0) zarad(h, i, 's', fen, null, s.toString());
    }

    private static final String DRUHY = "Nnbst";
    private static final int N = 0, PO = 1, NAJ = 2, DRUHY_PO = 4;

    private static Vys zText(String t) {            // "cp 12|pv" / "mate -3|pv"
        Vys v = new Vys();
        String[] c = t.split("\\|", 2), s = c[0].split(" ");
        if (s[0].equals("mate")) v.mat = Integer.parseInt(s[1]); else v.cp = Integer.parseInt(s[1]);
        if (!c[1].isEmpty()) v.pv = c[1].split(" ");
        return v;
    }

    /** Riadok "info" motora; dlhsia presna linia (x) len ked zacina celou kratkou (dlhaLinia). */
    private static Vys zRiadku(JSONObject j) throws JSONException {
        String r = j.getString("r");
        Vys v = new Vys();
        int m = r.indexOf(" score mate "), c = r.indexOf(" score cp ");
        if (m >= 0) v.mat = Integer.parseInt(r.substring(m + 12).split(" ")[0]);
        else if (c >= 0) v.cp = Integer.parseInt(r.substring(c + 10).split(" ")[0]);
        String pv = r.substring(r.indexOf(" pv ") + 4).trim(), x = j.optString("x", "").trim();
        v.pv = (x.startsWith(pv + " ") ? x : pv).split("\\s+");
        v.naj = j.getString("b");
        return v;
    }

    /**
     * Moze byt tento tah nepresnost, chyba, hruba chyba alebo Skvely? Sirsi vyber nez
     * verdiktVyhodnotenia na stranke (ta rozhodne): radsej linia navyse nez chybajuca.
     */
    private static boolean klucovy(Hra h, int i, boolean najlepsi) {
        Vys[] v = h.vys[i];
        if (v[PO] == null || v[N] == null) return false;
        int po = -v[PO].skore();                                    // z pohladu hraca, ktory tahal
        if (najlepsi) {                                             // Skvely: druhy najlepsi by bol chybou
            if (v[DRUHY_PO] == null) return false;
            int druhy = -v[DRUHY_PO].skore();
            return po - druhy >= 100;
        }
        int naj = v[NAJ] != null ? -v[NAJ].skore() : v[N].skore();
        int matN = v[N].mat, matSupera = v[PO].mat > 0 ? v[PO].mat : 0;
        if (naj >= 800 && po >= 800) return matN > 0 && matN <= 3;  // rozhodnuta: len kratky mat
        if (naj <= -800 && po <= -800) return matSupera > 0 && matN >= 0;
        if (matN != 0 || matSupera > 0) return true;
        int rozdiel = naj - po;
        return rozdiel >= 50 && !(po >= 300 && rozdiel <= 100);
    }

    /** Po vsetkych cislach poltahu: linia po zahranom tahu (trest) a po najlepsom. */
    private static void zaradLinie(Hra h, int i) throws JSONException {
        if (h.linie[i]) return;
        h.linie[i] = true;
        JSONObject p = h.polt.getJSONObject(i);
        String uci = p.getString("u");
        Vys v = h.vys[i][N];
        if (v == null || v.pv.length == 0 || !klucovy(h, i, v.naj.equals(uci))) return;
        Linia a = new Linia();
        a.fen = p.getString("f");
        a.pred = 1;
        a.tahy.add(uci);
        pridajTahy(a, h.vys[i][PO].pv, LINIA_ZACIATOK);
        predlz(h, i, a);
        Linia b = new Linia();
        b.fen = p.getString("f");
        pridajTahy(b, v.pv, LINIA_ZACIATOK);
        predlz(h, i, b);
    }

    private static void pridajTahy(Linia l, String[] pv, int najviac) {
        for (int k = 0; k < pv.length && k < najviac; k++) l.tahy.add(pv[k]);
    }

    private static void predlz(Hra h, int i, Linia l) {
        if (l.tahy.size() - l.pred >= LINIA || l.krok++ >= LINIA_KROKOV) return;
        StringBuilder s = new StringBuilder();
        for (String t : l.tahy) s.append(s.length() > 0 ? " " : "").append(t);
        Uloha u = new Uloha(h, i, 'c', l.fen, s.toString(), null, poradie++);
        u.linia = l;
        h.rad.add(u);
        h.zvysok[i]++;
    }

    /** Stranka hru prevzala, alebo ju hrac zastavil / zmazal. */
    private static synchronized void odober(String id) {
        Hra h = (id.startsWith("u:") ? ulohy : hry).remove(id);
        if (h == null) return;
        h.starty.clear();
        h.zrusena = true;
        h.rad.clear();
        for (Robotnik r : robotnici) if (r != null && r.teraz != null && r.teraz.h == h) r.zastavHladanie();
        for (Iterator<JSONObject> it = vysledky.iterator(); it.hasNext(); ) {
            if (id.equals(it.next().optString("h"))) it.remove();
        }
        if (hry.isEmpty() && h.pamat == null) Sluzba.zrusOznamenie(app);
        if (hry.isEmpty() && ulohy.isEmpty()) {
            if (!subor.delete() && subor.exists()) Log.w(TAG, "subor s vysledkami sa nezmazal");
        } else zapis("X", id);
        Praca.class.notifyAll();
    }

    /** Tuknutie na oznamenie o konci: id hry alebo "zoznam"; stranka to dostane raz, v dalsej odpovedi. */
    static synchronized void otvor(String kam) { otvor = kam; }

    private static synchronized void nastavLimit(int n) {
        limit = Math.max(1, Math.min(MOTOROV, n));
        Praca.class.notifyAll();
    }

    private static synchronized String stav(long od) throws JSONException {
        poslednyDotaz = SystemClock.elapsedRealtime();
        JSONArray v = new JSONArray();
        long po = od;
        boolean viac = false;
        for (JSONObject r : vysledky) {
            long q = r.getLong("q");
            if (q <= od) continue;
            if (v.length() >= DAVKA) { viac = true; break; }
            v.put(r);
            po = q;
        }
        JSONArray hh = new JSONArray();
        for (Hra h : hry.values()) {
            hh.put(new JSONObject().put("id", h.id).put("c", h.hlava.optInt("c")).put("zo", h.hlava.optInt("zo"))
                    .put("hr", h.hlava.optInt("hr")).put("hotove", h.hotove).put("spolu", h.spolu)
                    .put("stav", h.hotova ? "hotova" : h.prerusena ? "prerusena" : "bezi").put("pos", h.pos));
        }
        JSONArray uu = new JSONArray();            // pritomne vzdy - podla neho stranka vie, ze to balicek vie
        for (Hra h : ulohy.values()) {
            uu.put(new JSONObject().put("id", h.id.substring(2)).put("pos", h.pos).put("hotove", h.hotove)
                    .put("spolu", h.spolu).put("stav", h.hotova ? "hotova" : h.prerusena ? "prerusena" : "bezi"));
        }
        JSONObject o = new JSONObject().put("hry", hh).put("ulohy", uu).put("vysl", v).put("od", po).put("viac", viac);
        if (otvor != null) { o.put("otvor", otvor); otvor = null; }
        return "#SLUZBA\n" + o;
    }

    // ---------------- rad vypoctov ----------------

    private static synchronized Uloha dalsia(Robotnik r) {
        while (true) {
            boolean praca = false;
            for (Hra h : hry.values()) {
                if (h.hotova || h.prerusena) continue;
                if (!h.rad.isEmpty() || h.bezi > 0) praca = true;
                if (!h.rad.isEmpty() && r.idx < limit) {
                    r.teraz = h.rad.poll();
                    h.bezi++;
                    return r.teraz;
                }
            }
            for (Hra h : ulohy.values()) {
                if (h.hotova || h.prerusena) continue;
                if (!h.starty.isEmpty() || h.bezi > 0) praca = true;
                if (!h.starty.isEmpty() && r.idx < limit) {
                    r.teraz = new Uloha(h, 0, 'U', h.starty.poll(), null, null, 0);
                    h.bezi++;
                    if (beziaca() == null) Sluzba.text(app, h.text, h.nazov);
                    return r.teraz;
                }
            }
            if (!praca) {
                robotnici[r.idx] = null;
                boolean posledny = true;
                for (Robotnik x : robotnici) if (x != null) posledny = false;
                if (posledny) hlavny.postDelayed(Praca::koniec, 2500);
                Praca.class.notifyAll();
                return null;
            }
            try { Praca.class.wait(); } catch (InterruptedException e) { /* skusi znova */ }
        }
    }

    /** Vysledok jedneho hladania; v = null, ked motor zlyhal (stranka si chybajuce dopocita sama). */
    private static synchronized void hotovo(Robotnik r, Uloha u, JSONObject v) {
        r.teraz = null;
        Hra h = u.h;
        h.bezi--;
        if (h.zrusena) { Praca.class.notifyAll(); return; }
        int pred = percent(h);
        try {
            if (v != null && v.has("r")) {
                v.put("q", ++seq).put("h", h.id).put("d", String.valueOf(u.d)).put("f", u.fen);
                if (u.tah != null) v.put("m", u.tah);
                vysledky.add(v);
                h.pos = seq;
                zapis("R", v.toString());
                String naj = v.getString("b");
                JSONObject p = h.polt.getJSONObject(u.i);
                Vys vy = zRiadku(v);
                if (u.linia == null) h.vys[u.i][DRUHY.indexOf(u.d)] = vy;
                else { pridajTahy(u.linia, vy.pv, vy.pv.length); predlz(h, u.i, u.linia); }
                if (u.d == 'N') {
                    if (!naj.equals(p.getString("u"))) zarad(h, u.i, 'b', u.fen, naj, null);
                    else if (p.has("l") && vy.mat == 0 && vy.cp > -300) {     // ako moznySkvely
                        zaradDruhy(h, u.i, u.fen, naj, p.getString("l"));
                    }
                } else if (u.d == 's') zarad(h, u.i, 't', u.fen, naj, null);
            }
            if (h.zvysok[u.i] == 1) zaradLinie(h, u.i);       // toto bol posledny vypocet poltahu
        } catch (Exception e) { Log.e(TAG, "vysledok", e); }
        if (--h.zvysok[u.i] == 0) h.hotove++;
        if (h.hotove >= h.spolu) dokonci(h);
        Hra prva = beziaca();
        if (prva != null && (prva != h || percent(h) != pred)) Sluzba.text(app, text(prva), prva.nazov);
        Praca.class.notifyAll();
    }

    private static void dokonci(Hra h) {
        h.hotova = true;
        poslednaHotova = h;
        zapis("D", h.id + "\t" + h.pos);
        Log.i(TAG, "sluzba: hra " + h.id + " spocitana");
        ulohyZHry(h);
        // oznamenie o konci vyhodnotenia necaka na ulohy
        if (beziaca() == null) hlavny.postDelayed(Praca::ohlas, 2500);
    }

    private static Hra beziaca() {
        for (Hra h : hry.values()) if (!h.hotova && !h.prerusena) return h;
        return null;
    }

    /** To iste cislo ako v appke (sluzbaSprava na stranke). */
    private static int percent(Hra h) { return h.spolu == 0 ? 100 : 100 * h.hotove / h.spolu; }

    private static String text(Hra h) { return h.text.replace("{p}", String.valueOf(percent(h))); }

    /** 2,5 s po poslednom vypocte (medzitym mohla pribudnut dalsia hra). */
    private static void koniec() {
        synchronized (Praca.class) { for (Robotnik x : robotnici) if (x != null) return; }
        ohlas();
        Sluzba.ukonci();
    }

    /** Vsetky hry su vyhodnotene (ulohy sa mozu este pocitat): oznamenie, ak stranka nie je na obrazovke. */
    private static void ohlas() {
        String t = null, nazov = "", ciel = "zoznam";
        synchronized (Praca.class) {
            if (beziaca() != null) return;
            // stranka je na obrazovke (pyta sa kazdu sekundu) - oznamenie o konci netreba
            boolean vidi = SystemClock.elapsedRealtime() - poslednyDotaz < 2500;
            Hra p = poslednaHotova;
            if (!vidi && !hry.isEmpty() && p != null) {
                t = p.koniec;
                nazov = p.nazov;
                ciel = p.id;
                // spocitane hry, ktore stranka este neprevzala: spustene po jednej + hromadne (zo)
                int po1 = 0, zo = 0;
                for (Hra h : hry.values()) {
                    if (!h.hotova) continue;
                    if (h.hlava.optInt("hr") == 1) zo = Math.max(zo, h.hlava.optInt("zo")); else po1++;
                }
                if (po1 + zo > 1) {
                    if (!p.koniecN.isEmpty()) t = p.koniecN.replace("{n}", String.valueOf(po1 + zo));
                    nazov = "";
                    ciel = "zoznam";
                }
            }
            poslednaHotova = null;
        }
        if (t != null) Sluzba.oznam(app, t, nazov, ciel);
    }

    // ---------------- motor ----------------

    private static final class Robotnik extends Thread {
        final int idx;
        volatile Uloha teraz;
        private Process proces;
        private BufferedWriter von;
        private BufferedReader dnu;

        Robotnik(int idx) { super("sluzba-motor-" + idx); this.idx = idx; }

        private synchronized void posli(String t) throws java.io.IOException {
            von.write(t);
            von.flush();
        }

        void zastavHladanie() {
            try { if (von != null) posli("stop\n"); } catch (Exception ignored) { }
        }

        /** Jedna uloha: hladania za sebou na tomto motore; hotove sa pri pokracovani beru z pamate. */
        private void vyries(final Uloha u) {
            boolean ok = false, chyba = false;
            try {
                if (proces == null) spusti();
                Riesenie.ries(u.fen, new Riesenie.Hladac() {
                    @Override public Vys hladaj(char d, String fen, String tahy, String len) throws Exception {
                        Vys y = u.h.pamat.get(klucUlohy(d, fen, tahy));
                        if (y == null) {
                            if (u.h.zrusena || maUstupit(Robotnik.this)) throw new Ustup();
                            Uloha h = new Uloha(u.h, 0, d, fen, tahy.isEmpty() ? null : tahy, len, 0);
                            vysledokUlohy(h, pocitaj(h));
                            y = u.h.pamat.get(klucUlohy(d, fen, tahy));
                        }
                        return y == PRAZDNY ? null : y;
                    }
                    @Override public String[] pozicia(String fen, String tahy) throws Exception {
                        String f = fenPo(fen, tahy);
                        StringBuilder b = new StringBuilder();
                        posli("position fen " + f + "\ngo perft 1\nisready\n");
                        String s;
                        while (!(s = riadok()).equals("readyok")) {
                            int i = s.indexOf(": ");
                            if ((i == 4 || i == 5) && Character.isDigit(s.charAt(1))) b.append(' ').append(s, 0, i);
                        }
                        return new String[]{f, b.toString()};
                    }
                });
                ok = true;
            } catch (Ustup e) {
                // pokracuje sa neskor
            } catch (Exception e) {
                Log.e(TAG, "uloha, motor sluzby " + idx, e);
                chyba = true;
                zavri();
            }
            hotovaUloha(this, u, ok, chyba);
        }

        @Override public void run() {
            // motor (samostatny proces) prednost zdedi po vlakne, ktore ho spusti
            try { android.os.Process.setThreadPriority(prednost); } catch (Exception e) { Log.w(TAG, "prednost", e); }
            Uloha u;
            while ((u = dalsia(this)) != null) {
                if (u.d == 'U') { vyries(u); continue; }
                JSONObject v = null;
                for (int pokus = 0; pokus < 2 && v == null && !u.h.zrusena; pokus++) {
                    try {
                        if (proces == null) spusti();
                        v = pocitaj(u);
                    } catch (Exception e) {
                        Log.e(TAG, "motor sluzby " + idx, e);
                        zavri();
                    }
                }
                hotovo(this, u, v);
            }
            zavri();
        }

        private void spusti() throws Exception {
            proces = new ProcessBuilder(Motor.cesta(app)).redirectErrorStream(true).start();
            von = new BufferedWriter(new OutputStreamWriter(proces.getOutputStream()));
            dnu = new BufferedReader(new InputStreamReader(proces.getInputStream()));
        }

        private void zavri() {
            if (proces != null) proces.destroy();
            proces = null;
        }

        private String riadok() throws Exception {
            String s = dnu.readLine();
            if (s == null) throw new Exception("motor skoncil");
            return s;
        }

        /** Pozicia po tahoch: FEN povie sam motor; hlada sa potom z CISTEJ pozicie ako na
         *  stranke (s "moves" by poznal predoslu poziciu a opakovanie by menilo vysledok). */
        private String fenPo(String start, String tahy) throws Exception {
            if (tahy == null || tahy.isEmpty()) return start;
            posli("position fen " + start + " moves " + tahy + "\nd\nisready\n");
            String fen = null, s;
            while (!(s = riadok()).equals("readyok")) if (s.startsWith("Fen: ")) fen = s.substring(5).trim();
            if (fen == null) throw new Exception("motor nevratil FEN");
            return fen;
        }

        private JSONObject pocitaj(Uloha u) throws Exception {
            String fen = fenPo(u.fen, u.tah);
            posli("ucinewgame\nposition fen " + fen + "\ngo nodes " + (u.d == 'N' ? UZLY_N : UZLY_P)
                    + (u.len != null ? " searchmoves" + u.len : "") + "\n");
            if (u.h.zrusena) zastavHladanie();
            String info = null, presna = null, s;
            long uzly = 0;
            while (!(s = riadok()).startsWith("bestmove")) {
                if (!s.startsWith("info")) continue;
                int n = s.indexOf(" nodes ");
                if (n >= 0) uzly = Long.parseLong(s.substring(n + 7).split(" ")[0]);
                if (!s.contains(" pv ")) continue;
                info = s;
                if (!s.contains(" upperbound ") && !s.contains(" lowerbound ")) presna = s;
            }
            JSONObject v = new JSONObject();
            String[] b = s.split("\\s+");
            if (info == null || b.length < 2 || b[1].equals("(none)")) return v;    // mat alebo pat
            v.put("r", info).put("b", b[1]).put("u", uzly);
            if (presna != null && !presna.equals(info)) v.put("x", presna.substring(presna.indexOf(" pv ") + 4));
            return v;
        }
    }

    // ---------------- subor ----------------

    private static Hra zaznam(String id) { return (id.startsWith("u:") ? ulohy : hry).get(id); }

    private static void zapis(String druh, String text) {
        try (FileOutputStream f = new FileOutputStream(subor, true)) {
            f.write((druh + text + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { Log.e(TAG, "zapis vysledkov", e); }
    }

    /** Po novom spusteni procesu: hotove vysledky zostavaju, nedokoncene hry su "prerusena". */
    private static void nacitaj() {
        if (!subor.exists()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(subor), StandardCharsets.UTF_8))) {
            String s;
            while ((s = r.readLine()) != null) {
                if (s.length() < 2) continue;
                try {
                    String t = s.substring(1);
                    switch (s.charAt(0)) {
                        case 'H': {
                            Hra h = new Hra();
                            h.hlava = new JSONObject(t);
                            h.id = h.hlava.getString("id");
                            h.text = h.hlava.getString("text");
                            h.koniec = h.hlava.getString("koniec");
                            h.nazov = h.hlava.optString("nazov");
                            h.koniecN = h.hlava.optString("koniecN");
                            h.spolu = h.hlava.getInt("spolu");
                            h.prerusena = true;
                            hry.put(h.id, h);
                            break;
                        }
                        case 'U': {
                            JSONObject j = new JSONObject(t);
                            Hra h = zalozUlohy(j.getString("id"), j.getString("text"), j.optString("nazov"));
                            h.prerusena = true;
                            ulohy.put(h.id, h);
                            break;
                        }
                        case 'R': {
                            JSONObject v = new JSONObject(t);
                            Hra h = zaznam(v.getString("h"));
                            if (h == null) break;
                            if (h.pamat != null) h.pamat.put(klucUlohy(v.getString("d").charAt(0), v.getString("f"),
                                    v.optString("m")), zRiadku(v));
                            vysledky.add(v);
                            h.pos = v.getLong("q");
                            seq = Math.max(seq, h.pos);
                            break;
                        }
                        case 'D': {
                            Hra h = zaznam(t.split("\t")[0]);
                            if (h != null) { h.hotova = true; h.prerusena = false; h.hotove = h.spolu; }
                            break;
                        }
                        case 'X': {
                            (t.startsWith("u:") ? ulohy : hry).remove(t);
                            for (Iterator<JSONObject> it = vysledky.iterator(); it.hasNext(); )
                                if (t.equals(it.next().optString("h"))) it.remove();
                            break;
                        }
                        default:
                    }
                } catch (JSONException e) { Log.w(TAG, "poskodeny riadok vysledkov"); }
            }
        } catch (Exception e) { Log.e(TAG, "citanie vysledkov", e); }
        if (hry.isEmpty() && ulohy.isEmpty()) subor.delete();
        else Log.i(TAG, "sluzba: zo suboru hier " + hry.size() + ", vysledkov " + vysledky.size());
    }
}
