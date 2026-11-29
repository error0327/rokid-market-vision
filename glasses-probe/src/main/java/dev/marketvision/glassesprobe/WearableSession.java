package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class WearableSession implements AutoCloseable {
    private static final String SESSION = "wearable_session";
    private static final long POLL_MS = 2_000;
    private static final long NETWORK_RETRY_MS = 2_000;

    interface PairListener {
        void code(String pairingCode);
        void finished(int message);
    }

    private final SharedPreferences preferences;
    private final Handler handler;
    private final WearableClient client = new WearableClient();
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final ExecutorService lookups = Executors.newFixedThreadPool(2);
    private int pairingGeneration;
    private Runnable nextPoll;
    private boolean closed;

    WearableSession(SharedPreferences preferences, Handler handler) {
        this.preferences = preferences;
        this.handler = handler;
    }

    boolean isPaired() {
        return token() != null;
    }

    void start(PairListener listener) {
        cancel();
        requestPairing(pairingGeneration, listener, true);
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
                        preferences.edit().putString(SESSION, pendingToken).apply();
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

    void research(String title, Consumer<WearableClient.Research> done) {
        String current = token();
        if (current == null || closed) {
            done.accept(null);
            return;
        }
        lookups.execute(() -> {
            try {
                var found = client.research(current, title);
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
        if (current.equals(token())) preferences.edit().remove(SESSION).apply();
    }

    @Override
    public void close() {
        closed = true;
        cancel();
        control.shutdownNow();
        lookups.shutdownNow();
    }
}
