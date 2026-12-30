package app.chesschill;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClient.BillingResponseCode;
import com.android.billingclient.api.BillingClient.ProductType;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.install.model.UpdateAvailability;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Google Play (krok 12c, 24.12.2026): dostupna aktualizacia a dobrovolny prispevok.
 * Stranka posiela "#OBCHOD_STAV", "#OBCHOD_KUP <produkt>" a "#OBCHOD_AKTUALIZUJ"; odpoved je
 * "#OBCHOD\n{json}" s jednym z klucov:
 *   aktualizacia: true / false
 *   ceny: [{id, cena}] - cena v mene hraca od Google; prazdne = platba nie je dostupna
 *   platba: "ok" / "caka" / "zrusena" / "chyba"
 * Prispevok nic neodomyka. Nakup sa hned spotrebuje (consume) - da sa zopakovat a Google ho po
 * troch dnoch nevrati ako nepotvrdeny. Vsetko bezi na hlavnom vlakne.
 */
final class Obchod {
    private static final String TAG = Spustac.TAG;
    /** Produkty v Play Console (jednorazove). ID sa po zalozeni neda zmenit. */
    private static final String[] PRODUKTY = {"prispevok_2", "prispevok_5", "prispevok_10"};

    private static BillingClient klient;
    private static boolean pripajaSa;
    private static final List<Runnable> poPripojeni = new ArrayList<>();
    private static final Map<String, ProductDetails> produkty = new HashMap<>();
    private static Activity okno;            // Platba, kym je otvorene platobne okno

    static void prikaz(Context c, String sprava) {
        if (sprava.startsWith("#OBCHOD_STAV")) {
            aktualizacia(c);
            ceny(c);
        } else if (sprava.startsWith("#OBCHOD_AKTUALIZUJ")) {
            otvorObchod(c);
        } else if (sprava.startsWith("#OBCHOD_KUP ")) {
            String id = sprava.substring(12).trim();
            if (!produkty.containsKey(id)) { platba("chyba"); return; }
            try {
                c.startActivity(new Intent(c, Platba.class).putExtra("id", id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) { Log.w(TAG, "okno platby", e); platba("chyba"); }
        }
    }

    private static void posli(String kluc, Object hodnota) {
        try { Motor.odosli("#OBCHOD\n" + new JSONObject().put(kluc, hodnota)); }
        catch (JSONException e) { Log.w(TAG, "obchod", e); }
    }
    private static void platba(String stav) { Log.i(TAG, "platba: " + stav); posli("platba", stav); }

    // ---------------- aktualizacia ----------------

    private static void aktualizacia(Context c) {
        try {
            AppUpdateManagerFactory.create(c).getAppUpdateInfo()
                    .addOnSuccessListener(i -> {
                        boolean je = i.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE;
                        Log.i(TAG, "aktualizacia: " + je);
                        posli("aktualizacia", je);
                    })
                    // appka mimo Google Play, bez siete - tlacidlo sa nemeni
                    .addOnFailureListener(e -> Log.i(TAG, "aktualizacia neznama: " + e.getMessage()));
        } catch (Exception e) { Log.w(TAG, "aktualizacia", e); }
    }

    static void otvorObchod(Context c) {
        String id = "details?id=" + c.getPackageName();
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://" + id))
                    .setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try {
                c.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/" + id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e2) { Log.w(TAG, "obchod sa neotvoril", e2); }
        }
    }

    // ---------------- prispevok ----------------

    private static void pripoj(Context c, Runnable potom) {
        if (klient == null) {
            klient = BillingClient.newBuilder(c.getApplicationContext())
                    .setListener((v, nakupy) -> Motor.naHlavnom(() -> nakupene(v, nakupy)))
                    .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                    .build();
        }
        if (klient.isReady()) { potom.run(); return; }
        poPripojeni.add(potom);
        if (pripajaSa) return;
        pripajaSa = true;
        klient.startConnection(new BillingClientStateListener() {
            @Override public void onBillingSetupFinished(BillingResult v) {
                Motor.naHlavnom(() -> {
                    pripajaSa = false;
                    List<Runnable> r = new ArrayList<>(poPripojeni);
                    poPripojeni.clear();
                    if (v.getResponseCode() == BillingResponseCode.OK) for (Runnable x : r) x.run();
                    else {
                        Log.i(TAG, "platby nedostupne: " + v.getResponseCode() + " " + v.getDebugMessage());
                        posli("ceny", new JSONArray());
                        // priehladne okno Platba by inak zostalo otvorene a bralo dotyky (25.12.2026)
                        if (okno != null) koniec("chyba");
                    }
                });
            }
            @Override public void onBillingServiceDisconnected() {
                Motor.naHlavnom(() -> {
                    pripajaSa = false;
                    // spojenie padlo este pred pripojenim - na co sa cakalo, uz nepride
                    boolean cakaloSa = !poPripojeni.isEmpty();
                    poPripojeni.clear();
                    if (cakaloSa && okno != null) koniec("chyba");
                });
            }
        });
    }

    private static void ceny(Context c) {
        pripoj(c, () -> {
            nacitajProdukty(null);
            // nakup, ktory sa predtym nestihol spotrebovat (cakajuca platba, skoncena appka)
            klient.queryPurchasesAsync(
                    QueryPurchasesParams.newBuilder().setProductType(ProductType.INAPP).build(),
                    (v, nakupy) -> Motor.naHlavnom(() -> { for (Purchase p : nakupy) spotrebuj(p); }));
        });
    }

    /** Ceny od Google (klient je pripojeny); posle ich aj stranke. */
    private static void nacitajProdukty(Runnable potom) {
            List<QueryProductDetailsParams.Product> chcem = new ArrayList<>();
            for (String id : PRODUKTY) chcem.add(QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(id).setProductType(ProductType.INAPP).build());
            klient.queryProductDetailsAsync(
                    QueryProductDetailsParams.newBuilder().setProductList(chcem).build(),
                    (v, vysledok) -> Motor.naHlavnom(() -> {
                        if (v.getResponseCode() == BillingResponseCode.OK) {
                            produkty.clear();
                            for (ProductDetails d : vysledok.getProductDetailsList()) produkty.put(d.getProductId(), d);
                        }
                        JSONArray pole = new JSONArray();
                        for (String id : PRODUKTY) {
                            ProductDetails d = produkty.get(id);
                            if (d == null || d.getOneTimePurchaseOfferDetails() == null) continue;
                            try {
                                pole.put(new JSONObject().put("id", id)
                                        .put("cena", d.getOneTimePurchaseOfferDetails().getFormattedPrice()));
                            } catch (JSONException e) { Log.w(TAG, "cena", e); }
                        }
                        Log.i(TAG, "ceny: " + v.getResponseCode() + " " + pole);
                        posli("ceny", pole);
                        if (potom != null) potom.run();
                    }));
    }

    /** Vola Platba - platobne okno Google potrebuje aktivitu appky. */
    static void plat(Activity a, String id) {
        okno = a;
        pripoj(a, () -> {
            // proces medzitym skoncil a ceny si este nevypytal (27.12.2026)
            if (produkty.isEmpty()) nacitajProdukty(() -> okno(a, id));
            else okno(a, id);
        });
    }

    private static void okno(Activity a, String id) {
            ProductDetails d = produkty.get(id);
            if (d == null || a.isFinishing()) { koniec("chyba"); return; }
            BillingResult v = klient.launchBillingFlow(a, BillingFlowParams.newBuilder()
                    .setProductDetailsParamsList(Collections.singletonList(
                            BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d).build()))
                    .build());
            if (v.getResponseCode() != BillingResponseCode.OK) {
                Log.w(TAG, "platobne okno: " + v.getResponseCode() + " " + v.getDebugMessage());
                koniec("chyba");
            }
    }

    private static void koniec(String stav) {
        if (okno != null) { okno.finish(); okno = null; }
        platba(stav);
    }

    private static void nakupene(BillingResult v, List<Purchase> nakupy) {
        int kod = v.getResponseCode();
        if (kod == BillingResponseCode.OK && nakupy != null) {
            boolean caka = false;
            for (Purchase p : nakupy) {
                if (p.getPurchaseState() == Purchase.PurchaseState.PENDING) caka = true;
                else spotrebuj(p);
            }
            koniec(caka ? "caka" : "ok");
        } else {
            if (kod != BillingResponseCode.USER_CANCELED) Log.w(TAG, "platba " + kod + " " + v.getDebugMessage());
            koniec(kod == BillingResponseCode.USER_CANCELED ? "zrusena" : "chyba");
        }
    }

    private static void spotrebuj(Purchase p) {
        if (p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) return;
        klient.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(p.getPurchaseToken()).build(),
                (v, token) -> Log.i(TAG, "prispevok spotrebovany: " + v.getResponseCode()));
    }
}
