package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Retains undelivered revisions across activity restarts and retries outside the camera pipeline. */
final class WearableActivity implements AutoCloseable {
    private static final String OUTBOX = "display_activity_outbox";
    private static final int KEEP = 100;
    private static final long HEARTBEAT_MS = 10_000;
    private static final long RETRY_MS = 5_000;

    private record Revision(int order, LensHudView.Card card) {}
    private final LinkedHashMap<String, JSONObject> pending = new LinkedHashMap<>();
    private final LinkedHashMap<String, Revision> shown = new LinkedHashMap<>();
    private final SharedPreferences preferences;
    private final Handler handler;
    private final WearableClient client;
    private final Supplier<String> token;
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final Runnable tick = this::send;
    private boolean visible;
    private boolean sending;

    WearableActivity(SharedPreferences preferences, Handler handler, WearableClient client, Supplier<String> token) {
        this.preferences = preferences;
        this.handler = handler;
        this.client = client;
        this.token = token;
        try {
            var saved = new JSONArray(preferences.getString(OUTBOX, "[]"));
            for (int index = 0; index < saved.length(); index++) {
                var event = saved.getJSONObject(index);
                pending.put(event.getString("id"), event);
            }
        } catch (JSONException invalid) {
            pending.clear();
        }
    }

    void setVisible(boolean value) {
        visible = value;
        handler.removeCallbacks(tick);
        if (visible && !sending) handler.post(tick);
    }

    void record(ProductCards.Slot slot, LensHudView.Card card) {
        String id = slot.eventId().toString();
        var previous = shown.get(id);
        if (previous != null && previous.card().equals(card)) return;
        int revision = previous == null ? 1 : previous.order() + 1;
        try {
            var event = snapshot(slot, card, revision);
            shown.put(id, new Revision(revision, card));
            pending.put(id, event);
            if (shown.size() > KEEP) shown.remove(shown.keySet().iterator().next());
            if (pending.size() > KEEP) pending.remove(pending.keySet().iterator().next());
            persist();
            if (visible && !sending && token.get() != null) {
                handler.removeCallbacks(tick);
                handler.post(tick);
            }
        } catch (JSONException invalid) {
            // An invalid snapshot must not affect live recognition.
        }
    }

    private void send() {
        if (!visible || sending) return;
        String current = token.get();
        if (current == null) {
            handler.postDelayed(tick, HEARTBEAT_MS);
            return;
        }
        List<JSONObject> batch = new ArrayList<>(2);
        for (var event : pending.values()) {
            batch.add(event);
            if (batch.size() == 2) break;
        }
        sending = true;
        sender.execute(() -> {
            boolean delivered;
            try {
                client.publishActivity(current, new JSONArray(batch));
                delivered = true;
            } catch (IOException | JSONException unavailable) {
                delivered = false;
            }
            boolean acknowledged = delivered;
            handler.post(() -> complete(batch, acknowledged));
        });
    }

    private void complete(List<JSONObject> batch, boolean acknowledged) {
        sending = false;
        boolean changed = false;
        if (acknowledged) {
            for (var sent : batch) {
                String id = sent.optString("id");
                if (pending.get(id) == sent) {
                    pending.remove(id);
                    changed = true;
                }
            }
        }
        if (changed) persist();
        if (visible) handler.postDelayed(tick, !acknowledged ? RETRY_MS : pending.isEmpty() ? HEARTBEAT_MS : 100);
    }

    private void persist() {
        preferences.edit().putString(OUTBOX, new JSONArray(pending.values()).toString()).apply();
    }

    private static JSONObject snapshot(ProductCards.Slot slot, LensHudView.Card card, int revision) throws JSONException {
        var event = new JSONObject().put("id", slot.eventId().toString()).put("revision", revision)
            .put("shown_at", slot.wallTime()).put("name", trim(card.name(), 240)).put("has_price", card.hasPrice())
            .put("primary", trim(card.primary(), 400)).put("secondary", trim(card.secondary(), 240))
            .put("footnote", trim(card.footnote(), 400));
        var sources = card.sources();
        if (sources == null) return event;
        event.put("code", sources.code());
        var offer = sources.offer();
        if (offer != null) {
            event.put("chain", trim(offer.chain(), 120)).put("branch", trim(offer.branch(), 200))
                .put("provider", trim(offer.source(), 120)).put("published_at", trim(offer.publishedAt(), 80));
        }
        var web = sources.web();
        if (web != null) event.put("web_source", trim(web.source(), 255)).put("web_url", trim(web.url(), 1000));
        var catalog = sources.catalog();
        if (catalog != null) {
            event.put("catalog_url", trim(catalog.sourceUrl(), 300)).put("image_url", trim(catalog.imageUrl(), 350));
        }
        return event;
    }

    private static String trim(String value, int length) {
        if (value == null || value.length() <= length) return value;
        return value.substring(0, value.offsetByCodePoints(0, Math.min(length, value.codePointCount(0, value.length()))));
    }

    @Override
    public void close() {
        setVisible(false);
        sender.shutdownNow();
    }
}
