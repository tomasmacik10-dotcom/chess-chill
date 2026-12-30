package app.chesschill;

import android.app.AppComponentFactory;
import android.app.Service;
import android.content.Intent;
import android.os.Build;

import androidx.annotation.RequiresApi;

/**
 * Chrome sa pripaja k sluzbe s pevnym menom androidx...PostMessageService. Ta odovzdava spravy len
 * adrese, ktoru si Chrome pamata zo zaciatku - po ukonceni procesu je mrtva, aj ked je sedenie
 * obnovene. Preto za nu dosadi vlastnu sluzbu Kanal (Android 9+; starsi ostava pri povodnej).
 */
@RequiresApi(Build.VERSION_CODES.P)
public class Tovaren extends AppComponentFactory {
    @Override public Service instantiateService(ClassLoader cl, String meno, Intent i)
            throws ClassNotFoundException, IllegalAccessException, InstantiationException {
        if (meno.equals("androidx.browser.customtabs.PostMessageService")) return new Kanal();
        return super.instantiateService(cl, meno, i);
    }
}
