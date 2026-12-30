package app.chesschill;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Natívne motory Stockfish (libstockfish.so) pre stránku (krok 11c1, 20.12.2026).
 * Stránka ich čísluje a posiela "#M<číslo>\n<príkaz>"; každé číslo je samostatný proces,
 * ktorý vznikne pri prvom príkaze. Výstup ide späť ako "#M<číslo>\n<riadky>" v dávkach
 * po 15 ms (info riadkov sú desiatky za sekundu). "#KONIEC" motor ukončí, "#RESET"
 * ukončí všetky (nová stránka po obnovení).
 */
final class Motor {
    static final String TAG = Spustac.TAG;

    interface Prijemca { void posli(String text); }

    private static Context app;
    private static Prijemca prijemca;
    private static Handler handler;
    private static final Map<Integer, Motor> motory = new HashMap<>();

    private static String cesta;
    /**
     * Program Stockfishu pre procesor telefonu (22.12.2026, krok 11c4). libstockfish.so je v 64-bitovom
     * balicku rychlejsia zostava s instrukciami dotprod; procesory bez nich (starsie, napr. Cortex-A53,
     * A73) by na nej spadli, tie dostanu libstockfish_v8.so. V 32-bitovom je zostava jedina.
     * Vsetky zostavy pocitaju rovnake cisla.
     */
    static synchronized String cesta(Context c) {
        if (cesta != null) return cesta;
        String p = c.getApplicationInfo().nativeLibraryDir + "/";
        boolean v8 = new java.io.File(p + "libstockfish_v8.so").exists();
        cesta = p + (v8 && !dotprod() ? "libstockfish_v8.so" : "libstockfish.so");
        Log.i(TAG, "motor " + cesta.substring(p.length()));
        return cesta;
    }
    /** Maju dotprod VSETKY jadra? (proces moze bezat na hociktorom) */
    private static boolean dotprod() {
        try (BufferedReader r = new BufferedReader(new java.io.FileReader("/proc/cpuinfo"))) {
            boolean ma = false;
            for (String s; (s = r.readLine()) != null; ) {
                if (!s.startsWith("Features")) continue;
                if (!(s + " ").contains(" asimddp ")) return false;
                ma = true;
            }
            return ma;
        } catch (Exception e) { return false; }
    }

    static synchronized void init(Context c) {
        if (handler != null) return;
        app = c.getApplicationContext();
        HandlerThread vlakno = new HandlerThread("motor-davky");
        vlakno.start();
        handler = new Handler(vlakno.getLooper());
    }

    static synchronized void nastavPrijemcu(Prijemca p) { prijemca = p; }

    static void odosli(String text) {
        Prijemca p;
        synchronized (Motor.class) { p = prijemca; }
        if (p == null) return;
        try { p.posli(text); } catch (Exception e) { Log.e(TAG, "posielanie stranke", e); }
    }

    private static final Handler hlavne = new Handler(android.os.Looper.getMainLooper());
    static void naHlavnom(Runnable r) { hlavne.post(r); }

    /** Správa od stránky. */
    static void odStranky(String sprava) {
        if (sprava == null) return;
        if (sprava.startsWith("#PING")) { odosli("#PONG"); return; }    // zije proces balicka?
        if (sprava.startsWith("#RESET")) { zastavVsetky(); return; }
        if (sprava.startsWith("#SLUZBA")) { sluzba(sprava); return; }
        if (sprava.startsWith("#OBCHOD")) { naHlavnom(() -> Obchod.prikaz(app, sprava)); return; }
        if (!sprava.startsWith("#M")) return;
        int i = sprava.indexOf('\n');
        if (i < 0) return;
        int cislo;
        try { cislo = Integer.parseInt(sprava.substring(2, i)); } catch (Exception e) { return; }
        String prikaz = sprava.substring(i + 1);
        Motor m;
        synchronized (Motor.class) {
            m = motory.get(cislo);
            if (prikaz.startsWith("#KONIEC")) {
                if (m != null) { motory.remove(cislo); m.zastav(); }
                return;
            }
            if (m == null) {
                m = new Motor(cislo);
                motory.put(cislo, m);
                m.spusti();
            }
        }
        m.prikaz(prikaz);
    }

    /** Vyhodnotenie hier v sluzbe (krok 11c2) - prikazy opisuje Praca. */
    private static void sluzba(String sprava) {
        if (sprava.startsWith("#SLUZBA_OPRAVNENIE")) {
            if (!Ziadost.treba(app)) return;
            try {
                app.startActivity(new android.content.Intent(app, Ziadost.class)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) { Log.w(TAG, "okno opravnenia", e); }
            return;
        }
        Praca.init(app);
        String v = Praca.prikaz(sprava);
        if (v != null) odosli(v);
    }

    static synchronized void zastavVsetky() {
        for (Motor m : motory.values()) m.zastav();
        motory.clear();
    }

    // ---------------- jeden motor ----------------

    private final int cislo;
    private Process proces;
    private BufferedWriter vstup;
    private volatile boolean zastaveny;
    private final StringBuilder davka = new StringBuilder();
    private boolean naplanovane;

    private Motor(int cislo) { this.cislo = cislo; }

    private void spusti() {
        try {
            proces = new ProcessBuilder(cesta(app)).redirectErrorStream(true).start();
            vstup = new BufferedWriter(new OutputStreamWriter(proces.getOutputStream()));
            final Process p = proces;
            new Thread(() -> citaj(p), "motor-" + cislo).start();
            Log.i(TAG, "motor " + cislo + " spusteny");
        } catch (Exception e) {
            Log.e(TAG, "motor " + cislo + " sa nespustil", e);
            proces = null;
            odosli("#M" + cislo + "\n#CHYBA motor sa nespustil: " + e);
        }
    }

    private synchronized void prikaz(String text) {
        if (vstup == null) { odosli("#M" + cislo + "\n#CHYBA motor nebezi"); return; }
        try {
            vstup.write(text);
            if (!text.endsWith("\n")) vstup.write("\n");
            vstup.flush();
        } catch (Exception e) {
            Log.e(TAG, "zapis do motora " + cislo, e);
        }
    }

    private synchronized void zastav() {
        zastaveny = true;
        if (proces != null) { proces.destroy(); proces = null; vstup = null; }
    }

    private void citaj(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String s;
            while ((s = r.readLine()) != null) pridaj(s);
        } catch (Exception ignored) { }
        if (!zastaveny) {
            Log.w(TAG, "motor " + cislo + " skoncil sam");
            pridaj("#CHYBA motor skoncil");
        }
    }

    private void pridaj(String riadok) {
        synchronized (davka) {
            if (davka.length() > 0) davka.append('\n');
            davka.append(riadok);
            if (naplanovane) return;
            naplanovane = true;
        }
        handler.postDelayed(this::vyprazdni, 15);
    }

    private void vyprazdni() {
        String text;
        synchronized (davka) {
            text = davka.toString();
            davka.setLength(0);
            naplanovane = false;
        }
        if (!text.isEmpty() && !zastaveny) odosli("#M" + cislo + "\n" + text);
    }
}
