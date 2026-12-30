package app.chesschill;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * Tuknutie na oznamenie o konci vyhodnotenia (22.12.2026): odlozi, co ma stranka otvorit, a prepne
 * do appky ako ikona. Samotny Spustac na to nestaci - ked appka bezi, Android ju len vytiahne
 * dopredu a jeho onCreate (a teda ciel) sa nevykona. Nic nezobrazi, hned sa zavrie.
 */
public class Otvor extends Activity {
    @Override protected void onCreate(Bundle stav) {
        super.onCreate(stav);
        String kam = getIntent().getStringExtra("kam");
        if (stav == null && kam != null) Praca.otvor(kam);
        startActivity(spustac(this));
        finish();
    }

    /** To iste, co posle ikona na ploche: bezicu appku vytiahne dopredu, inak ju spusti. */
    static Intent spustac(Context c) {
        return new Intent(c, Spustac.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
