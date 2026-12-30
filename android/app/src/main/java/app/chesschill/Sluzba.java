package app.chesschill;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/**
 * Sluzba v popredi (krok 11c2): drzi proces appky a natívne motory nazive aj pri zhasnutej
 * obrazovke, kym sa vyhodnocuju hry (pocita ich Praca). Musi mat oznamenie - pravidlo Androidu;
 * bez povoleneho opravnenia bezi tiez, len oznamenie nevidno (overene 21.12.2026).
 * Texty posiela stranka uz prelozene: hore stav, pod nim nazov a datum hry (22.12.2026). Oznamenie je bez nazvu appky a bez tlacidla Zastaviť
 * (rozhodnutie pouzivatela). Tuknutie pocas vypoctu otvori appku tam, kde bola; oznamenie
 * o konci Prehlad hry, pri viacerych hrach Ulozene hry (22.12.2026, trieda Otvor).
 */
public class Sluzba extends Service {
    private static final String TAG = Spustac.TAG;
    private static final String KANAL = "vyhodnotenie";
    private static final int ID = 1, ID_KONIEC = 2;
    private static final long ZAMOK_MS = 60 * 60 * 1000L;

    private static volatile Sluzba bezi;
    private static volatile String nazovKanala = "Chess Chill";
    private static volatile String poslednyText = "";
    private PowerManager.WakeLock zamok;

    /** Spusti sluzbu (alebo len prepise text); vrati "ok" alebo dovod, preco Android odmietol. */
    static String spusti(Context c, String text, String nazov, String kanal) {
        nazovKanala = kanal;
        Sluzba s = bezi;
        if (s != null) { s.predlzZamok(); return "ok"; }      // text sa meni sam s percentami
        try {
            c.startForegroundService(new Intent(c, Sluzba.class).putExtra("text", text).putExtra("nazov", nazov));
            return "ok";
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    static void text(Context c, String text, String nazov) {
        Sluzba s = bezi;
        String cely = text + '\n' + nazov;
        if (s == null || cely.equals(poslednyText)) return;
        poslednyText = cely;
        s.predlzZamok();
        c.getSystemService(NotificationManager.class).notify(ID, s.oznamenie(text, nazov, null));
    }

    /** Oznamenie o konci vyhodnotenia (sluzba moze dalej pocitat ulohy); `ciel` = id hry / "zoznam". */
    static void oznam(Context c, String text, String nazov, String ciel) {
        Sluzba s = bezi;
        if (s != null) c.getSystemService(NotificationManager.class).notify(ID_KONIEC, s.oznamenie(text, nazov, ciel));
    }

    /** Vsetko spocitane, aj ulohy: sluzba skonci. */
    static void ukonci() {
        Sluzba s = bezi;
        if (s == null) return;
        bezi = null;          // hra pridana odteraz spusti sluzbu znova
        s.stopSelf();
    }

    static void zrusOznamenie(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID_KONIEC);
    }

    @Override public void onCreate() {
        super.onCreate();
        // nazov kanala vidi hrac v nastaveniach oznameni appky
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(KANAL, nazovKanala, NotificationManager.IMPORTANCE_LOW));
        // procesor nesmie pri zhasnutej obrazovke zaspat - inak motor stoji
        zamok = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chesschill:vyhodnotenie");
        zamok.setReferenceCounted(false);
        predlzZamok();
    }

    /** Poistka: bez pokroku vo vypocte zamok najneskor po hodine vyprsi. */
    private void predlzZamok() { zamok.acquire(ZAMOK_MS); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String text = intent != null ? intent.getStringExtra("text") : null;
        if (text == null) text = "…";
        String nazov = intent != null ? intent.getStringExtra("nazov") : null;
        try {
            Notification n = oznamenie(text, nazov, null);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(ID, n);
            }
            bezi = this;
            zrusOznamenie(this);
            Log.i(TAG, "sluzba v popredi");
        } catch (Exception e) {
            // vypocet bezi dalej, len bez zaruky, ze ho system v pozadi necha
            Log.e(TAG, "startForeground zlyhal", e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private Notification oznamenie(String text, String nazov, String ciel) {
        boolean priebeh = ciel == null;
        Intent otvor = priebeh ? Otvor.spustac(this) : new Intent(this, Otvor.class).putExtra("kam", ciel);
        PendingIntent pi = PendingIntent.getActivity(this, priebeh ? 0 : 1, otvor,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, KANAL)
                .setSmallIcon(R.drawable.ic_oznamenie)
                .setColor(Spustac.POZADIE)
                .setContentIntent(pi)
                .setOngoing(priebeh)
                .setAutoCancel(!priebeh)
                .setOnlyAlertOnce(true);
        if (nazov == null || nazov.isEmpty()) b.setContentText(text);
        else b.setContentTitle(text).setContentText(nazov)          // dlhy nazov po rozbaleni cely
                .setStyle(new Notification.BigTextStyle().bigText(nazov));
        // Android 12+ oznamenie sluzby inak ukaze az po 10 s (hlasene 21.12.2026)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    @Override public void onDestroy() {
        if (bezi == this) bezi = null;
        poslednyText = "";
        if (zamok != null && zamok.isHeld()) zamok.release();
        Log.i(TAG, "sluzba skoncila");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
