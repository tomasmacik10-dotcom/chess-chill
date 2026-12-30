package app.chesschill;

/** Vysledok hladania motora v tvare, aky treba na vyber klucovych tahov, linii a uloh. */
final class Vys {
    int cp, mat;                            // mat = 0: nie je mat
    String[] pv = new String[0];
    String naj = "";                        // bestmove (pv z nedokoncenej iteracie sa moze lisit)
    int skore() { return mat > 0 ? 100000 - mat : mat < 0 ? -100000 - mat : cp; }
}
