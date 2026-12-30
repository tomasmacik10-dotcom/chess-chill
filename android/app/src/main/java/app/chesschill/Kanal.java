package app.chesschill;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.support.customtabs.ICustomTabsCallback;
import android.support.customtabs.IPostMessageService;
import android.util.Log;

import androidx.browser.customtabs.CustomTabsClient;

/** Spravy zo stranky (posiela ich Chrome) - vid Tovaren. Spracuju sa na hlavnom vlakne, v poradi. */
public class Kanal extends Service {
    private final Handler hlavne = new Handler(Looper.getMainLooper());
    private volatile int overeny = -1;       // uid prehliadaca, ktory uz presiel kontrolou

    private final IPostMessageService.Stub spojka = new IPostMessageService.Stub() {
        @Override public void onMessageChannelReady(ICustomTabsCallback c, Bundle extras) {
            if (odPrehliadaca()) hlavne.post(Spustac::kanalPripraveny);
        }
        @Override public void onPostMessage(ICustomTabsCallback c, String sprava, Bundle extras) {
            if (odPrehliadaca()) hlavne.post(() -> Motor.odStranky(sprava));
        }
        @Override public int getInterfaceVersion() { return IPostMessageService.VERSION; }
    };

    /** Sluzba je verejna (Chrome je ina appka) - prikazy smie posielat len prehliadac s Custom Tabs. */
    private boolean odPrehliadaca() {
        int uid = Binder.getCallingUid();
        if (uid == overeny) return true;
        String[] mena = getPackageManager().getPackagesForUid(uid);
        if (mena != null) for (String m : mena) {
            if (m.equals(CustomTabsClient.getPackageName(this, java.util.Collections.singletonList(m), true))) {
                overeny = uid;
                return true;
            }
        }
        Log.w(Spustac.TAG, "sprava od cudzej appky, uid " + uid);
        return false;
    }

    @Override public void onCreate() {
        super.onCreate();
        Spustac.pripravApp(this);
    }

    @Override public IBinder onBind(Intent i) { return spojka; }
}
