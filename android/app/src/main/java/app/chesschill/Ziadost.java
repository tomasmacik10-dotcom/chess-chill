package app.chesschill;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.io.IOException;

/**
 * Kratke priehladne okno appky (krok 11c2): otazku na opravnenie oznameni (Android 13+) moze
 * ukazat len vlastne okno appky, navrchu je pritom Chrome. Po odpovedi sa hned zavrie. Stranka
 * si ho vyziada pri kazdom vyhodnoteni hry; opyta sa len raz za instalaciu (23.12.2026). To si
 * pamata balicek, nie stranka - udaje v Chrome odinstalovanie prezili a po novej instalacii sa uz
 * nikdy neopytala. Subor je mimo zalohy Googlu, inak by ho nova instalacia mohla dostat spat.
 */
public class Ziadost extends Activity {
    private static File znacka(Context c) { return new File(c.getNoBackupFilesDir(), "oznamenia-opytane"); }

    static boolean treba(Context c) {
        return Build.VERSION.SDK_INT >= 33 && !znacka(c).exists()
                && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
    }

    @Override protected void onCreate(Bundle stav) {
        super.onCreate(stav);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            if (stav == null) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            return;   // zavrie sa po odpovedi
        }
        finish();
    }

    @Override public void onRequestPermissionsResult(int kod, String[] opr, int[] vysl) {
        boolean ok = vysl.length > 0 && vysl[0] == PackageManager.PERMISSION_GRANTED;
        Log.i(Spustac.TAG, "opravnenie oznameni: " + (ok ? "povolene" : "odmietnute"));
        try { znacka(this).createNewFile(); } catch (IOException e) { Log.w(Spustac.TAG, "znacka oznameni", e); }
        finish();
    }

    @Override public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
