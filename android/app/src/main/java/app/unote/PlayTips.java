package app.unote;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tips through Google Play Billing.
 *
 * The products are consumable one-time products (tip2, tip5, tip10, tip25, tip50). A tip unlocks
 * nothing, so a completed purchase is consumed straight away - consuming also acknowledges it, so
 * Play does not refund it after three days - and the same amount can be tipped again.
 *
 * Results are reported on the main thread as one of:
 *   "purchased", "cancelled", "pending", "not-found", "unavailable", "error"
 */
public class PlayTips {

    public interface Done {
        void onResult(String result);
    }

    private static final Map<Integer, String> PRODUCTS = new HashMap<Integer, String>();
    static {
        PRODUCTS.put(2, "tip2");
        PRODUCTS.put(5, "tip5");
        PRODUCTS.put(10, "tip10");
        PRODUCTS.put(25, "tip25");
        PRODUCTS.put(50, "tip50");
    }

    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private BillingClient client;
    private boolean connected;
    private boolean connecting;
    private Runnable queued;
    private Done callback;
    private boolean reported;

    private final PurchasesUpdatedListener purchasesUpdated = new PurchasesUpdatedListener() {
        @Override
        public void onPurchasesUpdated(BillingResult result, List<Purchase> purchases) {
            if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                if (purchases == null || purchases.isEmpty()) {
                    finish("error");
                    return;
                }
                boolean bought = false;
                for (Purchase p : purchases) {
                    int state = p.getPurchaseState();
                    if (state == Purchase.PurchaseState.PURCHASED) {
                        bought = true;
                        consume(p.getPurchaseToken(), new Consumed() {
                            @Override public void onConsumed(boolean ok) {
                                finish(ok ? "purchased" : "error");
                            }
                        });
                    } else if (state == Purchase.PurchaseState.PENDING) {
                        finish("pending");
                    }
                }
                if (!bought) {
                    finish("error");
                }
            } else if (result.getResponseCode() == BillingClient.BillingResponseCode.USER_CANCELED) {
                finish("cancelled");
            } else {
                finish("error");
            }
        }
    };

    private interface Consumed {
        void onConsumed(boolean ok);
    }

    public PlayTips(Activity activity) {
        this.activity = activity;
    }

    /** Buy the tip for [dollars] and report what happened through [done]. */
    public void buy(final int dollars, final Done done) {
        final String sku = PRODUCTS.get(dollars);
        if (sku == null) {
            done.onResult("not-found");
            return;
        }
        callback = done;
        reported = false;
        main.post(new Runnable() {
            @Override
            public void run() {
                ensureConnected(new Runnable() {
                    @Override
                    public void run() {
                        launch(sku);
                    }
                });
            }
        });
    }

    /** Drop the connection when the screen that owns it is gone. */
    public void destroy() {
        connected = false;
        connecting = false;
        queued = null;
        callback = null;
        try {
            if (client != null) {
                client.endConnection();
            }
        } catch (Exception ignored) {
        }
        client = null;
    }

    private void ensureConnected(final Runnable then) {
        if (client == null) {
            client = BillingClient.newBuilder(activity)
                    .setListener(purchasesUpdated)
                    .enablePendingPurchases(
                            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                    .enableAutoServiceReconnection()
                    .build();
        }
        if (connected) {
            then.run();
            return;
        }
        if (connecting) {
            queued = then;
            return;
        }
        connecting = true;
        queued = then;
        client.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(BillingResult result) {
                connecting = false;
                if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    connected = true;
                    drainPending();
                    Runnable next = queued;
                    queued = null;
                    if (next != null) {
                        next.run();
                    } else {
                        finish("error");
                    }
                } else {
                    queued = null;
                    finish("unavailable");
                }
            }

            @Override
            public void onBillingServiceDisconnected() {
                connected = false;
            }
        });
    }

    private void launch(String sku) {
        final BillingClient c = client;
        if (c == null) {
            finish("unavailable");
            return;
        }
        ProductDetailsResponseListenerImpl listener = new ProductDetailsResponseListenerImpl(c);
        QueryProductDetailsParams.Product product = QueryProductDetailsParams.Product.newBuilder()
                .setProductId(sku)
                .setProductType(BillingClient.ProductType.INAPP)
                .build();
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(product))
                .build();
        c.queryProductDetailsAsync(params, listener);
    }

    private class ProductDetailsResponseListenerImpl
            implements com.android.billingclient.api.ProductDetailsResponseListener {
        private final BillingClient c;

        ProductDetailsResponseListenerImpl(BillingClient c) {
            this.c = c;
        }

        @Override
        public void onProductDetailsResponse(
                BillingResult result,
                com.android.billingclient.api.QueryProductDetailsResult detailsResult) {
            if (result.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                finish(result.getResponseCode() == BillingClient.BillingResponseCode.BILLING_UNAVAILABLE
                        ? "unavailable" : "error");
                return;
            }
            List<ProductDetails> list = detailsResult.getProductDetailsList();
            ProductDetails details = (list == null || list.isEmpty()) ? null : list.get(0);
            if (details == null) {
                finish("not-found");
                return;
            }
            BillingFlowParams.ProductDetailsParams.Builder builder =
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                            .setProductDetails(details);
            ProductDetails.OneTimePurchaseOfferDetails offer = null;
            List<ProductDetails.OneTimePurchaseOfferDetails> offers =
                    details.getOneTimePurchaseOfferDetailsList();
            if (offers != null && !offers.isEmpty()) {
                offer = offers.get(0);
            }
            if (offer == null) {
                offer = details.getOneTimePurchaseOfferDetails();
            }
            String token = offer == null ? null : offer.getOfferToken();
            if (token != null && !token.isEmpty()) {
                builder.setOfferToken(token);
            }
            BillingFlowParams flow = BillingFlowParams.newBuilder()
                    .setProductDetailsParamsList(Collections.singletonList(builder.build()))
                    .build();
            BillingResult started = c.launchBillingFlow(activity, flow);
            if (started.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                finish(started.getResponseCode() == BillingClient.BillingResponseCode.BILLING_UNAVAILABLE
                        ? "unavailable" : "error");
            }
        }
    }

    /** Consume anything a previous run or a pending purchase left owned, so it can be bought again. */
    private void drainPending() {
        final BillingClient c = client;
        if (c == null) {
            return;
        }
        QueryPurchasesParams params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.INAPP)
                .build();
        c.queryPurchasesAsync(params, new com.android.billingclient.api.PurchasesResponseListener() {
            @Override
            public void onQueryPurchasesResponse(BillingResult result, List<Purchase> purchases) {
                if (result.getResponseCode() == BillingClient.BillingResponseCode.OK && purchases != null) {
                    for (Purchase p : purchases) {
                        if (p.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                            consume(p.getPurchaseToken(), new Consumed() {
                                @Override public void onConsumed(boolean ok) { }
                            });
                        }
                    }
                }
            }
        });
    }

    private void consume(String token, final Consumed done) {
        final BillingClient c = client;
        if (c == null) {
            done.onConsumed(false);
            return;
        }
        c.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(token).build(),
                new com.android.billingclient.api.ConsumeResponseListener() {
                    @Override
                    public void onConsumeResponse(BillingResult result, String purchaseToken) {
                        done.onConsumed(result.getResponseCode() == BillingClient.BillingResponseCode.OK);
                    }
                });
    }

    private void finish(String result) {
        if (reported) {
            return;
        }
        reported = true;
        final Done cb = callback;
        callback = null;
        final String r = result;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (cb != null) {
                    cb.onResult(r);
                }
            }
        });
    }
}
