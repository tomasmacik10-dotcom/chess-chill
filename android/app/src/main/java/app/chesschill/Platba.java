package app.chesschill;

import android.app.Activity;
import android.os.Bundle;

/**
 * Priehladne okno appky (krok 12c): platobne okno Google Play sa da otvorit len z vlastnej aktivity,
 * navrchu je pritom Chrome. Po platbe ho zavrie Obchod.
 */
public class Platba extends Activity {
    @Override protected void onCreate(Bundle stav) {
        super.onCreate(stav);
        String id = getIntent().getStringExtra("id");
        // obnovena po ukonceni procesu: vysledok uz nema kto dorucit, nakup spotrebuje Obchod neskor
        if (stav != null || id == null) { finish(); return; }
        Obchod.plat(this, id);
    }

    @Override public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
