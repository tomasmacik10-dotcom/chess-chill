package app.chesschill;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Neviditelna aktivita: prebudi proces balicka a obnovi spojenie s otvorenou strankou. */
public class Spojenie extends Activity {
    @Override protected void onCreate(Bundle stav) {
        super.onCreate(stav);
        if ("1".equals(getIntent().getStringExtra("nanovo"))) {
            // vyzva Obnoviť aplikáciu (24.12.2026): stranke, ktoru Chrome obnovil po vlastnom
            // skonceni, sa kanal uz neda pripojit - zavriet ju a spustit appku nanovo
            startActivity(new Intent(this, Spustac.class).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        } else if (getIntent().getStringExtra("kup") != null) {
            // > Okno platby (27.12.2026): po obnove spojenia appka nema vlastne okno na obrazovke a
            // > Android jej start aktivity z pozadia ticho zablokuje. Tuto aktivitu otvoril Chrome,
            // > takze dalsiu otvorit smie. Platbu potvrdzuje az hrac v okne Google Play.
            Spustac.pripravApp(this);
            startActivity(new Intent(this, Platba.class).putExtra("id", getIntent().getStringExtra("kup"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if ("1".equals(getIntent().getStringExtra("obchod"))) {
            Obchod.otvorObchod(this);
        } else {
            Spustac.obnov(this);
        }
        finish();
    }
}
