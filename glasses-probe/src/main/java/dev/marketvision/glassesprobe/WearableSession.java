package dev.marketvision.glassesprobe;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import dev.marketvision.link.HotspotOffer;
import org.json.JSONException;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class WearableSession implements AutoCloseable {
    private static final String SESSION = "wearable_session";
    private static final String HOTSPOT = "wearable_phone_hotspot";
    private static final long POLL_MS = 2_000;
    private static final long NETWORK_RETRY_MS = 2_000;

    interface PairListener {
        default void code(String pairingCode) {}
        void finished(int message);
    }

    private final SharedPreferences preferences;
    private final Handler handler;
    private final WearableClient client = new WearableClient();
    private final WearableActivity activity;
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final ExecutorService lookups = Executors.newFixedThreadPool(2);
    private final ExecutorService webSearches = Executors.newFixedThreadPool(2);
    private int pairingGeneration;
    private Runnable nextPoll;
    private PhoneHotspot pendingHotspot;
    private PhoneHotspot activeHotspot;
    private boolean restoreAttempted;
    private boolean closed;

    WearableSession(SharedPreferences preferences, Handler handler) {
        this.preferences = preferences;
        this.handler = handler;
        activity = new WearableActivity(preferences, handler, client, this::token);
        client.useHotspot(preferences.contains(HOTSPOT), null);
    }

    void setActivityVisible(boolean visible) { activity.setVisible(visible); }

    void recordActivity(ProductCards.Slot slot, LensHudView.Card card) { activity.record(slot, card); }

    boolean isPaired() {
        return token() != null;
    }

    void start(PairListener listener) {
        cancel();
        requestPairing(pairingGeneration, listener, true);
    }

    boolean usesHotspot() {
        return preferences.contains(HOTSPOT);
    }

    void restoreHotspot(Context context, Consumer<Boolean> ready) {
        if (restoreAttempted || activeHotspot != null || !isPaired()) return;
        var saved = HotspotOffer.Hotspot.parse(preferences.getString(HOTSPOT, null));
        if (saved == null) return;
        restoreAttempted = true;
        try {
            var link = new PhoneHotspot(context, handler, saved);
            link.connect(connected -> {
                if (!connected && activeHotspot == link) {
                    client.useHotspot(true, null);
                    activeHotspot = null;
                }
                ready.accept(connected);
            });
            activeHotspot = link;
            client.useHotspot(true, link);
        } catch (GeneralSecurityException | RuntimeException error) {
            ready.accept(false);
        }
    }

    void startHotspot(Context context, HotspotOffer offer, PairListener listener) {
        cancel();
        int generation = pairingGeneration;
        // Android permits one local-only Wi-Fi request from this app at a time.
        closeActiveHotspot();
        try {
            var link = new PhoneHotspot(context, handler, offer.hotspot());
            pendingHotspot = link;
            link.connect(ready -> {
                if (generation != pairingGeneration) return;
                if (!ready) {
                    finish(generation, listener, R.string.pair_hotspot_failed);
                    return;
                }
                control.execute(() -> redeemHotspot(generation, link, offer, listener));
            });
        } catch (GeneralSecurityException | RuntimeException error) {
            finish(generation, listener, R.string.pair_hotspot_failed);
        }
    }

    private void redeemHotspot(int generation, PhoneHotspot link, HotspotOffer offer, PairListener listener) {
        try {
            String assigned = client.pairWithPhone(link, offer.code());
            handler.post(() -> {
                if (generation != pairingGeneration) return;
                pendingHotspot = null;
                activeHotspot = link;
                preferences.edit().putString(SESSION, assigned).putString(HOTSPOT, offer.hotspot().encode()).apply();
                client.useHotspot(true, link);
                finish(generation, listener, R.string.pair_success);
            });
        } catch (WearableClient.HttpError error) {
            int message = error.status == 401 ? R.string.pair_expired : R.string.pair_phone_backend_failed;
            handler.post(() -> finish(generation, listener, message));
        } catch (IOException | JSONException error) {
            handler.post(() -> finish(generation, listener, R.string.pair_hotspot_failed));
        }
    }

    private void requestPairing(int generation, PairListener listener, boolean retryAllowed) {
        control.execute(() -> {
            try {
                WearableClient.Pairing pairing = client.start();
                handler.post(() -> {
                    if (generation != pairingGeneration) return;
                    listener.code(pairing.code());
                    poll(generation, pairing.token(), SystemClock.elapsedRealtime() + pairing.expiresIn() * 1_000L,
                        listener);
                });
            } catch (IOException error) {
                handler.post(() -> {
                    if (generation != pairingGeneration) return;
                    if (retryAllowed) {
                        nextPoll = () -> requestPairing(generation, listener, false);
                        handler.postDelayed(nextPoll, NETWORK_RETRY_MS);
                    } else {
                        finish(generation, listener, R.string.pair_server_unreachable);
                    }
                });
            } catch (JSONException error) {
                handler.post(() -> finish(generation, listener, R.string.pair_server_unreachable));
            }
        });
    }

    void cancel() {
        pairingGeneration++;
        if (nextPoll != null) handler.removeCallbacks(nextPoll);
        nextPoll = null;
        if (pendingHotspot != null) pendingHotspot.close();
        pendingHotspot = null;
    }

    private void poll(int generation, String pendingToken, long expiresAt, PairListener listener) {
        if (SystemClock.elapsedRealtime() >= expiresAt) {
            finish(generation, listener, R.string.pair_expired);
            return;
        }
        control.execute(() -> {
            try {
                boolean paired = client.paired(pendingToken);
                handler.post(() -> {
                    if (generation != pairingGeneration) return;
                    if (paired) {
                        preferences.edit().putString(SESSION, pendingToken).remove(HOTSPOT).apply();
                        closeActiveHotspot();
                        finish(generation, listener, R.string.pair_success);
                    } else {
                        schedule(generation, pendingToken, expiresAt, listener);
                    }
                });
            } catch (WearableClient.HttpError error) {
                handler.post(() -> {
                    if (error.status == 401) finish(generation, listener, R.string.pair_expired);
                    else schedule(generation, pendingToken, expiresAt, listener);
                });
            } catch (IOException | JSONException error) {
                handler.post(() -> schedule(generation, pendingToken, expiresAt, listener));
            }
        });
    }

    private void schedule(int generation, String pendingToken, long expiresAt, PairListener listener) {
        if (generation != pairingGeneration) return;
        nextPoll = () -> poll(generation, pendingToken, expiresAt, listener);
        handler.postDelayed(nextPoll, POLL_MS);
    }

    private void finish(int generation, PairListener listener, int message) {
        if (generation == pairingGeneration) {
            cancel();
            listener.finished(message);
        }
    }

    void disconnect(Consumer<Boolean> done) {
        String current = token();
        if (current == null) {
            done.accept(true);
            return;
        }
        control.execute(() -> {
            try {
                client.revoke(current);
                handler.post(() -> {
                    if (closed) return;
                    forget(current);
                    done.accept(true);
                });
            } catch (IOException | JSONException error) {
                handler.post(() -> { if (!closed) done.accept(false); });
            }
        });
    }

    void lookup(String code, boolean details, Consumer<WearableClient.Lookup> done) {
        String current = token();
        if (current == null || closed) {
            done.accept(null);
            return;
        }
        lookups.execute(() -> {
            try {
                WearableClient.Lookup found = client.lookup(current, code, details);
                handler.post(() -> { if (!closed) done.accept(current.equals(token()) ? found : null); });
            } catch (WearableClient.HttpError error) {
                handler.post(() -> {
                    if (closed) return;
                    if (error.status == 401) forget(current);
                    done.accept(null);
                });
            } catch (IOException | JSONException error) {
                handler.post(() -> { if (!closed) done.accept(null); });
            }
        });
    }

    void identify(List<String> names, Consumer<Map<String, WearableClient.NameMatch>> done) {
        String current = token();
        if (current == null || closed) {
            done.accept(null);
            return;
        }
        lookups.execute(() -> {
            try {
                var found = client.identify(current, names);
                handler.post(() -> {
                    if (!closed) done.accept(current.equals(token()) ? found : null);
                });
            } catch (WearableClient.HttpError error) {
                handler.post(() -> {
                    if (closed) return;
                    if (error.status == 401) forget(current);
                    done.accept(null);
                });
            } catch (IOException | JSONException error) {
                handler.post(() -> { if (!closed) done.accept(null); });
            }
        });
    }

    void research(String title, String code, Consumer<WearableClient.Research> done) {
        String current = token();
        if (current == null || closed) {
            done.accept(null);
            return;
        }
        webSearches.execute(() -> {
            try {
                var found = client.research(current, title, code);
                handler.post(() -> {
                    if (!closed) done.accept(current.equals(token()) ? found : null);
                });
            } catch (IOException | JSONException error) {
                handler.post(() -> { if (!closed) done.accept(null); });
            }
        });
    }

    private String token() {
        return preferences.getString(SESSION, null);
    }

    private void forget(String current) {
        if (current.equals(token())) {
            preferences.edit().remove(SESSION).remove(HOTSPOT).apply();
            closeActiveHotspot();
        }
    }

    private void closeActiveHotspot() {
        client.useHotspot(usesHotspot(), null);
        if (activeHotspot != null) activeHotspot.close();
        activeHotspot = null;
    }

    @Override
    public void close() {
        closed = true;
        activity.close();
        cancel();
        closeActiveHotspot();
        control.shutdownNow();
        lookups.shutdownNow();
        webSearches.shutdownNow();
    }
}
