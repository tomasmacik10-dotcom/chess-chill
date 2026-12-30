package app.chesschill;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ImageView;

import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.browser.customtabs.CustomTabsService;
import androidx.browser.customtabs.CustomTabsServiceConnection;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;
import androidx.browser.trusted.TrustedWebActivityDisplayMode;
import androidx.browser.trusted.splashscreens.SplashScreenParamKey;
import androidx.browser.trusted.splashscreens.SplashScreenVersion;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;

/**
 * Spustac appky: otvori https://chesschill.app v Chrome ako Trusted Web Activity - na celu
 * obrazovku a bez adresneho riadka (Chrome to overi cez /.well-known/assetlinks.json).
 * Appka sama je stale webova stranka; tento obal sa meni len pri zmene samotneho balicka.
 *
 * Kanal sprav medzi strankou a appkou (cesta 1 zo skusky 19.12.2026) nesie od kroku 11c1
 * prikazy pre natívny Stockfish (trieda Motor).
 */
public class Spustac extends Activity {
    static final String TAG = "CHESSCHILL";
    static final Uri POVOD = Uri.parse("https://chesschill.app");
    static final Uri ADRESA = Uri.parse("https://chesschill.app/");
    static final int POZADIE = 0xFF62492E;   // --pozadie appky, theme_color v manifeste

    // spojenie s Chrome drzi kontext appky, nie aktivita - aktivita sa po navrate z TWA zavrie
    private static CustomTabsServiceConnection spojenie;
    private static CustomTabsSession session;
    private static Context app;
    private static final int SEDENIE = 77;   // stale cislo - podla neho Chrome spozna obnovene sedenie

    @Override protected void onCreate(Bundle stav) {
        super.onCreate(stav);
        // Appka uz bezi, len ju system pri tuknuti na ikonu nepoznal (prve spustenie inym sposobom,
        // napr. "Otvoriť" po instalacii) - inak by vznikla dalsia kopia stranky (21.12.2026)
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        Motor.init(this);
        // po obnove aktivity (system ju zrusil, kym bola TWA navrchu) uz TWA bezi
        if (stav != null) return;

        String chrome = prehliadac(this);
        if (chrome == null) {
            // ziadny prehliadac s Custom Tabs - aspon otvorit stranku v hocijakom prehliadaci
            Log.w(TAG, "prehliadac s Custom Tabs sa nenasiel");
            otvorObycajne();
            return;
        }
        Log.i(TAG, "prehliadac: " + chrome);
        spusti(chrome);
    }

    /**
     * Prehliadac pre appku (26.12.2026, navrh po otazke "co ak hrac nema Chrome"): Chrome vzdy, ked v
     * telefone je - s nim je vsetko odskusane (kanal sprav, motor, platba). Dovtedy mal prednost
     * PREDVOLENY prehliadac: pri Firefoxe sa appka otvorila s listou a bez natívneho motora, hoci
     * Chrome bol nainstalovany. Bez Chrome: predvoleny, ak vie Trusted Web Activity, potom hociktory,
     * ktory to vie, nakoniec predvoleny s Custom Tabs (appka s listou). null = ziadny.
     */
    static String prehliadac(Context c) {
        String chrome = CustomTabsClient.getPackageName(c,
                Collections.singletonList("com.android.chrome"), true);
        if (chrome != null) return chrome;
        String predvoleny = CustomTabsClient.getPackageName(c, null);
        String twa = null;
        for (ResolveInfo r : c.getPackageManager().queryIntentServices(
                new Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION), PackageManager.GET_RESOLVED_FILTER)) {
            if (r.serviceInfo == null || r.filter == null
                    || !r.filter.hasCategory(CustomTabsService.TRUSTED_WEB_ACTIVITY_CATEGORY)) continue;
            if (r.serviceInfo.packageName.equals(predvoleny)) return predvoleny;
            if (twa == null) twa = r.serviceInfo.packageName;
        }
        return twa != null ? twa : predvoleny;
    }

    /** Navrat z TWA (Spat na prvej obrazovke stranky) - spustac zavriet tiez. */
    @Override protected void onRestart() {
        super.onRestart();
        finish();
    }

    private void spusti(String chrome) {
        app = getApplicationContext();
        if (spojenie != null) { try { app.unbindService(spojenie); } catch (Exception ignored) { } }
        spojenie = new CustomTabsServiceConnection() {
            @Override public void onCustomTabsServiceConnected(ComponentName n, CustomTabsClient klient) {
                klient.warmup(0);
                session = klient.newSession(volania(), SEDENIE);
                if (session == null) { Log.e(TAG, "session null"); otvorObycajne(); return; }
                // povod pre kanal sprav (stranka a appka sa navzajom overia)
                session.validateRelationship(CustomTabsService.RELATION_USE_AS_ORIGIN, POVOD, null);
                if (isFinishing()) return;
                // uvodna obrazovka v Chrome (kym sa stranka nevykresli - inak tam blikne biela);
                // obrazok sa posiela cez subor, preto mimo hlavneho vlakna
                final String prehliadac = n.getPackageName();
                if (vieUvod(prehliadac)) {
                    new Thread(() -> {
                        boolean ok = posliUvod(prehliadac);
                        runOnUiThread(() -> otvorTwa(ok));
                    }).start();
                } else {
                    otvorTwa(false);
                }
            }
            @Override public void onServiceDisconnected(ComponentName n) {
                Log.i(TAG, "Chrome odpojeny");
                session = null;
            }
        };
        if (!CustomTabsClient.bindCustomTabsService(app, chrome, spojenie)) otvorObycajne();
    }

    /** Vie prehliadac ukazat uvodnu obrazovku TWA? (kategoria v jeho sluzbe Custom Tabs;
     *  androidx.browser 1.10 uz pomocnu triedu TrustedWebUtils nema) */
    private boolean vieUvod(String prehliadac) {
        Intent i = new Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION).setPackage(prehliadac);
        ResolveInfo r = getPackageManager().resolveService(i, PackageManager.GET_RESOLVED_FILTER);
        return r != null && r.filter != null && r.filter.hasCategory(SplashScreenVersion.V1);
    }

    /** Ulozi obrazok uvodnej obrazovky (ikona velka 288 dp ako systemova) a posle ho Chrome. */
    private boolean posliUvod(String prehliadac) {
        try {
            Bitmap obr = BitmapFactory.decodeResource(getResources(), R.drawable.uvod_ikona);
            File priecinok = new File(getCacheDir(), "uvod");
            priecinok.mkdirs();
            File subor = new File(priecinok, "uvod.png");
            try (FileOutputStream von = new FileOutputStream(subor)) {
                obr.compress(Bitmap.CompressFormat.PNG, 100, von);
            }
            CustomTabsSession s = session;
            boolean ok = false;
            if (s != null) {
                Uri u = FileProvider.getUriForFile(this, getPackageName() + ".subory", subor);
                grantUriPermission(prehliadac, u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                // Chrome 152+ overuje, ze subor smie citat aj volajuca appka; vlastnikovi Android
                // pridelenie nezaznamena - s PERSISTABLE ano (android-browser-helper #623, PR #648)
                grantUriPermission(getPackageName(), u, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                ok = s.receiveFile(u, CustomTabsService.FILE_PURPOSE_TRUSTED_WEB_ACTIVITY_SPLASH_IMAGE, null);
            }
            Log.i(TAG, "uvodna obrazovka pre Chrome: " + ok);
            return ok;
        } catch (Exception e) {
            Log.w(TAG, "uvodna obrazovka zlyhala", e);
            return false;
        }
    }

    private void otvorTwa(boolean sUvodom) {
        if (isFinishing() || session == null) return;
        twa(sUvodom).build(session).launchTrustedWebActivity(this);
    }

    /** Kratsia strana obrazovky aspon 600 dp - bezna hranica Androidu pre tablet. */
    private static boolean tablet() {
        return app != null && app.getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    private static TrustedWebActivityIntentBuilder twa(boolean sUvodom) {
        return twa(sUvodom, ADRESA);
    }

    private static TrustedWebActivityIntentBuilder twa(boolean sUvodom, Uri adresa) {
        CustomTabColorSchemeParams farby = new CustomTabColorSchemeParams.Builder()
                .setToolbarColor(POZADIE)
                .setNavigationBarColor(POZADIE)
                .setNavigationBarDividerColor(POZADIE)
                .build();
        TrustedWebActivityIntentBuilder twa = new TrustedWebActivityIntentBuilder(adresa)
                .setDefaultColorSchemeParams(farby)
                // Tablet (29.12.2026, Tab S9 FE, Android 16, Chrome 159): pri kazdom spusteni necha Chrome
                // stranku o vysku skrytej listy nizsiu a hore ostane jeho pas (chyba Chrome). Farbi ho podla
                // rezimu - v svetlom takmer biely, v tmavom tmavosivy; appka je tmava, preto vzdy tmavy.
                // Skryt listy uz v tejto aktivite nepomohlo.
                .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
                // ako PWA s display: fullscreen - listy skryte, potiahnutim sa ukazu.
                // DEFAULT (21.12.2026): SHORT_EDGES skusane dvakrat - stranka je o 34 bodov nizsia uz
                // od spustenia a prepnutie viewport-fit to NEOPRAVI. S DEFAULT pas hore po odomknuti
                // opravuje stranka (prepne viewport-fit), vid krok 11 v docs/plan.md.
                // Tablet (1.7, 30.12.2026): sticky = false - potiahnutie listy vtedy okno prepocita a pas hore
                // (vid vyssie) zmizne, ako v appke z webu; so sticky sa lista ukaze len NAD strankou a pas
                // zostane. Telefony ostavaju na sticky (stranka pri potiahnuti neposkoci).
                .setDisplayMode(new TrustedWebActivityDisplayMode.ImmersiveMode(!tablet(),
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT));
        if (sUvodom) {
            Bundle p = new Bundle();
            p.putInt(SplashScreenParamKey.KEY_BACKGROUND_COLOR, POZADIE);
            p.putInt(SplashScreenParamKey.KEY_SCALE_TYPE, ImageView.ScaleType.CENTER.ordinal());
            p.putInt(SplashScreenParamKey.KEY_FADE_OUT_DURATION_MS, 250);
            twa.setSplashScreenParams(p);
        }
        return twa;
    }

    private void otvorObycajne() {
        if (isFinishing()) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, ADRESA));
            finish();
        } catch (ActivityNotFoundException e) {
            // v telefone nie je ziadny prehliadac (26.12.2026) - dovtedy by appka spadla
            Log.w(TAG, "ziadny prehliadac");
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage(R.string.bez_prehliadaca)
                    .setPositiveButton("Google Play", (d, w) -> {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW,
                                    Uri.parse("market://details?id=com.android.chrome")));
                        } catch (ActivityNotFoundException ignored) { }
                    })
                    .setOnDismissListener(d -> finish())
                    .show();
        }
    }

    private static CustomTabsCallback volania() {
        return new CustomTabsCallback() {
            @Override public void onRelationshipValidationResult(int vztah, Uri povod, boolean ok, Bundle extras) {
                Log.i(TAG, "overenie vztahu " + povod + ": " + ok);
            }
            @Override public void onNavigationEvent(int udalost, Bundle extras) {
                if (udalost == NAVIGATION_FINISHED && session != null) ziadajKanal(0);
            }
            private void ziadajKanal(int pokus) {
                CustomTabsSession s = session;
                if (s == null) return;
                boolean ok = s.requestPostMessageChannel(POVOD, POVOD, new Bundle())
                        || s.requestPostMessageChannel(POVOD);
                Log.i(TAG, "kanal sprav - ziadost " + pokus + ": " + ok);
                if (!ok && pokus < 4)
                    new Handler(Looper.getMainLooper()).postDelayed(() -> ziadajKanal(pokus + 1), 700);
            }
            // Android 8 (bez Tovarne) - inak kanal obsluhuje Kanal
            @Override public void onMessageChannelReady(Bundle extras) { kanalPripraveny(); }
            @Override public void onPostMessage(String sprava, Bundle extras) {
                Motor.odStranky(sprava);
            }
        };
    }

    /** Chrome otvoril kanal so strankou: prva sprava nesie port. Hlavne vlakno. */
    static void kanalPripraveny() {
        final CustomTabsSession s = session;
        // novy proces pri otvorenej stranke - Chrome sa pripojil skor, nez vzniklo sedenie
        if (s == null) { if (app != null) obnov(app); return; }
        Motor.nastavPrijemcu(text -> {
            int r = s.postMessage(text, null);
            if (r != CustomTabsService.RESULT_SUCCESS) Log.w(TAG, "postMessage: " + r);
        });
        // stranka podla nej prejde na natívny motor; 2 = balicek vie obnovit spojenie, 3 = aj spustit appku nanovo,
        // 4 = platbu a obchod otvori aj cez odkaz (Spojenie, 27.12.2026)
        Log.i(TAG, "kanal sprav pripraveny: " + s.postMessage("#NATIVNY 4 " + app.getPackageName(), null));
    }

    /**
     * Obnova spojenia (21.12.2026): system proces balicka v pozadi ukoncil a stranka v Chrome zije
     * dalej. Sedenie s rovnakym cislom Chrome spozna a otvori tej istej stranke novy kanal, bez
     * jej nacitania. Vola Spojenie (na ziadost stranky) a kanalPripraveny.
     */
    static void pripravApp(Context c) {
        app = c.getApplicationContext();
        Motor.init(app);
    }

    private static long obnovaOd;
    static void obnov(Context c) {
        app = c.getApplicationContext();
        Motor.init(app);
        long teraz = SystemClock.elapsedRealtime();
        if (obnovaOd > 0 && teraz - obnovaOd < 1000) return;       // prave bezi
        obnovaOd = teraz;
        String chrome = prehliadac(app);
        if (chrome == null) return;
        if (spojenie != null) { try { app.unbindService(spojenie); } catch (Exception ignored) { } }
        spojenie = new CustomTabsServiceConnection() {
            @Override public void onCustomTabsServiceConnected(ComponentName n, CustomTabsClient klient) {
                // bez warmup Chrome po vlastnom restarte overenie aj kanal odmietne (24.12.2026)
                klient.warmup(0);
                session = klient.newSession(volania(), SEDENIE);
                if (session == null) { Log.e(TAG, "obnova: session null"); return; }
                session.validateRelationship(CustomTabsService.RELATION_USE_AS_ORIGIN, POVOD, null);
                Log.i(TAG, "obnova spojenia: "
                        + session.requestPostMessageChannel(POVOD, POVOD, new Bundle()));
            }
            @Override public void onServiceDisconnected(ComponentName n) { session = null; }
        };
        CustomTabsClient.bindCustomTabsService(app, chrome, spojenie);
    }
}
