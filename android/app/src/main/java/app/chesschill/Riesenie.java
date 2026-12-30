package app.chesschill;

import java.util.ArrayList;
import java.util.List;

/**
 * Riesenie ulohy z vlastnej hry (krok 11c5, 22.12.2026): tie iste hladania v tom istom poradi ako
 * rieseniUlohy() na stranke. O ulohe ROZHODUJE STRANKA - tu ide len o to, aby vsetky cisla nasla
 * hotove. Preto je test "je tah jednoznacny?" sirsi nez jej verdiktVyhodnotenia: radsej hladanie
 * navyse nez chybajuce. Trieda nepotrebuje Android, da sa vyskusat na PC.
 */
final class Riesenie {
    static final int MAX_TAHOV = 5, ZISK = 2;        // ULOHY_MAX_TAHOV, ULOHA_ZISK na stranke

    interface Hladac {
        /** 'N' najlepsi tah, 'n' pozicia, 's' druhy najlepsi (len z tahov `len`); null = mat alebo pat. */
        Vys hladaj(char druh, String fen, String tahy, String len) throws Exception;
        /** FEN po tahoch a legalne tahy v nej (z motora). */
        String[] pozicia(String fen, String tahy) throws Exception;
    }

    private Riesenie() { }

    static void ries(String start, Hladac h) throws Exception {
        boolean biely = start.split(" ")[1].equals("w");
        int m0 = material(start, biely);
        String tahy = "";
        for (int k = 0; k < MAX_TAHOV; k++) {
            Vys n = h.hladaj('N', start, tahy, null);
            if (n == null) return;
            String poN = spoj(tahy, n.naj);
            if (n.mat <= 0) {
                String[] p = h.pozicia(start, tahy);
                String len = bez(zorad(p[0], p[1]), n.naj);
                if (!len.isEmpty()) {
                    Vys d = h.hladaj('s', start, tahy, len);
                    if (d != null) {
                        Vys po2 = h.hladaj('n', start, spoj(tahy, d.naj), null);
                        if (po2 == null) return;             // aj druhy tah konci hru
                        if (!mozeBytChyba(n, po2, h.hladaj('n', start, poN, null))) return;
                    }
                }
            }
            Vys o = h.hladaj('n', start, poN, null);
            if (o == null) return;                           // mat alebo pat
            tahy = spoj(poN, o.naj);
            if (material(h.pozicia(start, tahy)[0], biely) - m0 >= ZISK) return;
        }
    }

    /**
     * Moze byt tah chyba alebo hruba chyba? `n` = pozicia pred nim, `po` = po nom, `naj` = po
     * najlepsom tahu (oboje z pohladu supera). Sirsie nez verdiktVyhodnotenia na stranke.
     */
    static boolean mozeBytChyba(Vys n, Vys po, Vys naj) {
        if (n.mat > 0) return po.mat >= 0;                   // mat zostal = nanajvys nepresnost
        if (po.mat > 0) return n.mat == 0;                   // pusteny mat
        if (n.mat < 0) return true;
        int s = naj != null ? -naj.skore() : n.skore(), t = -po.skore();
        return s - t > 100 && t < 300 && s > -850;           // vyhrate po nom alebo davno prehrate = miernejsie
    }

    static String spoj(String a, String b) { return a.isEmpty() ? b : a + " " + b; }

    private static String bez(List<String> tahy, String t) {
        StringBuilder b = new StringBuilder();
        for (String x : tahy) if (!x.equals(t)) b.append(' ').append(x);
        return b.toString();
    }

    static int material(String fen, boolean biely) {
        int v = 0;
        for (char c : fen.substring(0, fen.indexOf(' ')).toCharArray()) {
            int i = "pnbrq".indexOf(Character.toLowerCase(c));
            if (i >= 0) v += (Character.isUpperCase(c) == biely ? 1 : -1) * new int[]{1, 3, 3, 5, 9}[i];
        }
        return v;
    }

    /**
     * Legalne tahy v poradi, v akom ich dava generujTahy() na stranke. Motor nimi zacina hladanie,
     * takze ine poradie by mohlo dat ine cislo.
     */
    static List<String> zorad(String fen, String legalne) {
        char[] pole = new char[64];
        int i = 0;
        for (char c : fen.substring(0, fen.indexOf(' ')).toCharArray()) {
            if (c == '/') continue;
            if (Character.isDigit(c)) i += c - '0'; else pole[i++] = Character.toLowerCase(c);
        }
        List<String> t = new ArrayList<>();
        for (String x : legalne.trim().split("\\s+")) if (!x.isEmpty()) t.add(x);
        t.sort((a, b) -> Integer.compare(kluc(pole, a), kluc(pole, b)));
        return t;
    }

    private static final int[][] SKOKY = {{-2, -1}, {-2, 1}, {-1, -2}, {-1, 2}, {1, -2}, {1, 2}, {2, -1}, {2, 1}};
    private static final int[][] LUCE = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}, {-1, -1}, {-1, 1}, {1, -1}, {1, 1}};

    private static int kluc(char[] pole, String t) {
        int s = t.charAt(0) - 'a', r = '8' - t.charAt(1);
        int ds = t.charAt(2) - 'a' - s, dr = '8' - t.charAt(3) - r, od = r * 8 + s, smer = 0, dlzka = 0;
        char f = pole[od];
        if (f == 'p') {
            smer = ds == 0 ? (Math.abs(dr) == 1 ? 0 : 1) : ds < 0 ? 2 : 3;
            dlzka = t.length() > 4 ? "qrbn".indexOf(t.charAt(4)) : 0;
        } else if (f == 'n') {
            for (int k = 0; k < 8; k++) if (SKOKY[k][0] == dr && SKOKY[k][1] == ds) smer = k;
        } else if (f == 'k' && Math.abs(ds) == 2) {
            smer = ds > 0 ? 8 : 9;                           // rosady az na konci, kratka prva
        } else {
            for (int k = 0; k < 8; k++) if (LUCE[k][0] == Integer.signum(dr) && LUCE[k][1] == Integer.signum(ds)) smer = k;
            dlzka = Math.max(Math.abs(dr), Math.abs(ds));
        }
        return od * 1000 + smer * 10 + dlzka;
    }
}
