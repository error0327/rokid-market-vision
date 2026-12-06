package dev.marketvision.glassesprobe;

import android.content.Context;
import android.os.SystemClock;
import android.text.BidiFormatter;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

final class LensMarket {
    private static final int CACHE_LIMIT = 24;
    private static final long SUCCESS_TTL_MS = 65_000;
    private static final long RETRY_MS = 7_000;

    private record Entry(WearableClient.Lookup result, long expires) {}
    private record NameEntry(WearableClient.NameMatch match, boolean available, long expires) {}
    private record WebEntry(WearableClient.Research result, long expires) {}
    private record ResearchKey(String title, String code) {}
    record SceneCard(long id, String code, String name, int status,
                     WearableClient.WebFacts web) {
        String message(Context context) {
            return web == null ? context.getString(status) : webLine(context);
        }

        String webLine(Context context) {
            if (web == null) return "";
            var rating = web.rating();
            if (rating == null) return context.getString(R.string.scene_web_result, web.source());
            return ratingLabel(context, rating) + " · " + web.source();
        }

        String webDetails(Context context) {
            if (web == null) return "";
            String summary = web.name() + "\n" + webLine(context);
            if (!web.description().isBlank()) summary += "\n" + web.description();
            return summary + "\n" + web.url();
        }
    }

    private final Context context;
    private final WearableSession session;
    private final Runnable redraw;
    private final Map<String, Entry> cache = new LinkedHashMap<>();
    private final Set<String> pending = new HashSet<>();
    private final Map<String, NameEntry> names = new LinkedHashMap<>();
    private final Map<ResearchKey, WebEntry> web = new LinkedHashMap<>();
    private final Set<ResearchKey> webPending = new HashSet<>();
    private boolean webEnabled;
    private boolean webUnconfigured;
    private int webGeneration;
    private List<PackageTracks.Query> latestQueries = List.of();
    private Consumer<List<SceneCard>> sceneListener;
    private boolean identifying;
    private final NumberFormat money;
    private final BidiFormatter bidi;
    private int generation;

    LensMarket(Context context, WearableSession session, Runnable redraw) {
        this.context = context;
        this.session = session;
        this.redraw = redraw;
        var locale = context.getResources().getConfiguration().getLocales().get(0);
        money = NumberFormat.getCurrencyInstance(locale);
        money.setCurrency(Currency.getInstance("ILS"));
        bidi = BidiFormatter.getInstance(locale);
    }

    LensHudView.Card card(ProductCards.Slot slot) {
        var track = slot.track();
        var result = track.result();
        var facts = webEnabled && result != null ? result.web() : null;
        String code = track.code();
        Entry entry = activeLookup(code);
        if (code != null && session.isPaired() && entry == null && pending.size() < 2 && pending.add(code)) {
            request(code);
        }
        var lookup = entry == null ? null : entry.result();
        var offer = lookup == null ? null : lookup.recentOffer();
        String fromLookup = lookup == null ? null : productName(lookup);
        String name = firstText(track.name(), !Objects.equals(fromLookup, code) ? fromLookup : null,
            facts == null ? null : facts.name(), track.researchTitle(), track.title(), code,
            context.getString(R.string.scene_reading));
        String packageFact = lookup == null || lookup.product() == null ? ""
            : firstText(lookup.product().quantity(), lookup.product().ingredients());
        String titleKey = name.toLowerCase(Locale.ROOT);
        String reading = track.readings().stream().filter(line -> !titleKey.contains(line.toLowerCase(Locale.ROOT)))
            .findFirst().orElse("");
        String fact = firstText(facts == null ? null : facts.description(), packageFact, reading);
        String secondary = facts == null ? "" : facts.rating() == null
            ? facts.source() : ratingLabel(context, facts.rating());

        var sources = new LensHudView.Sources(code, offer, facts, lookup == null ? null : lookup.product());
        if (offer != null) {
            return new LensHudView.Card(slot.position(), name, bidi.unicodeWrap(format(offer.price())),
                true, secondary, fact, sources);
        }
        String state;
        if (code == null && track.title().isBlank()) state = context.getString(R.string.scene_show_barcode);
        else if (!session.isPaired()) state = context.getString(R.string.scene_pair_prices);
        else if (code != null && entry == null) state = context.getString(R.string.scene_checking_price);
        else if (code == null && facts == null && result != null) state = result.message(context);
        else state = context.getString(R.string.scene_no_price);
        return new LensHudView.Card(slot.position(), name, firstText(fact, state), false,
            secondary, fact.isBlank() ? "" : state, sources);
    }

    private Entry activeLookup(String code) {
        if (code == null) return null;
        Entry saved = cache.get(code);
        return saved != null && saved.expires() > SystemClock.elapsedRealtime() ? saved : null;
    }

    private static String firstText(String... choices) {
        for (String value : choices) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    private static String ratingLabel(Context context, WearableClient.Rating rating) {
        var scale = NumberFormat.getNumberInstance(context.getResources().getConfiguration().getLocales().get(0));
        scale.setMaximumFractionDigits(1);
        return context.getString(R.string.scene_rating_count, rating.value(), scale.format(rating.outOf()),
            scale.format(rating.count()));
    }

    void identify(List<PackageTracks.Query> queries, Consumer<List<SceneCard>> result) {
        long now = SystemClock.elapsedRealtime();
        names.values().removeIf(entry -> entry.expires() <= now);
        web.values().removeIf(entry -> entry.expires() <= now);
        latestQueries = queries;
        sceneListener = result;
        maybeResearch(queries);
        notifyScene();
        identifyNames();
    }

    private void identifyNames() {
        if (identifying || !session.isPaired()) return;
        var unresolved = latestQueries.stream().filter(query -> query.code() == null)
            .collect(java.util.stream.Collectors.toList());
        List<String> unknown = Stream.concat(unresolved.stream().map(PackageTracks.Query::title),
                unresolved.stream().flatMap(query -> query.candidates().stream())).filter(text -> !text.isEmpty())
            .distinct().filter(text -> !names.containsKey(text)).limit(8).collect(java.util.stream.Collectors.toList());
        if (unknown.isEmpty()) return;
        identifying = true;
        int requestGeneration = generation;
        session.identify(unknown, found -> {
            if (requestGeneration != generation) return;
            identifying = false;
            long completed = SystemClock.elapsedRealtime();
            for (String text : unknown) {
                if (names.size() >= 64) names.remove(names.keySet().iterator().next());
                names.put(text, new NameEntry(found == null ? null : found.get(text), found != null,
                    completed + (found == null ? RETRY_MS : 20_000)));
            }
            notifyScene();
        });
    }

    void setWebEnabled(boolean enabled) {
        webEnabled = enabled;
        webGeneration++;
        web.clear();
        webPending.clear();
        webUnconfigured = false;
        maybeResearch(latestQueries);
        notifyScene();
    }

    private void notifyScene() {
        if (sceneListener != null) {
            sceneListener.accept(sceneCards(latestQueries));
        }
    }

    private void maybeResearch(List<PackageTracks.Query> queries) {
        if (!webEnabled || webUnconfigured || !session.isPaired()) return;
        for (var query : queries) {
            var key = researchKey(query);
            if ((!key.title().isEmpty() || key.code() != null) && webPending.size() < 2
                    && savedResearch(key) == null && webPending.stream().noneMatch(pendingKey ->
                        key.code() != null && pendingKey.code() != null && PackageTracks.sameCode(key.code(), pendingKey.code()))
                    && webPending.add(key)) {
                requestResearch(key);
            }
        }
    }

    private ResearchKey researchKey(PackageTracks.Query query) {
        Entry entry = activeLookup(query.code());
        String lookupName = entry == null || entry.result() == null ? null : productName(entry.result());
        String title = PackageTracks.usableName(query.name()) ? query.name()
            : PackageTracks.usableName(lookupName) ? lookupName : query.title();
        return new ResearchKey(title, query.code());
    }

    private WebEntry savedResearch(ResearchKey key) {
        var exact = web.get(key);
        if (key.code() == null || (exact != null && exact.result() != null && exact.result().facts() != null)) return exact;
        for (var entry : web.values()) {
            var facts = entry.result() == null ? null : entry.result().facts();
            if (facts != null && facts.code() != null && PackageTracks.sameCode(key.code(), facts.code())) return entry;
        }
        return exact;
    }

    private void requestResearch(ResearchKey key) {
        int requestGeneration = webGeneration;
        session.research(key.title(), key.code(), reply -> {
            if (requestGeneration != webGeneration) return;
            webPending.remove(key);
            if (reply != null && "unconfigured".equals(reply.status())) webUnconfigured = true;
            long lifetime = reply == null || "unavailable".equals(reply.status()) ? 15_000 : 180_000;
            if (web.size() >= CACHE_LIMIT) web.remove(web.keySet().iterator().next());
            web.put(key, new WebEntry(reply, SystemClock.elapsedRealtime() + lifetime));
            notifyScene();
        });
    }

    private List<SceneCard> sceneCards(List<PackageTracks.Query> queries) {
        return queries.stream().map(query -> {
            if (!session.isPaired()) return new SceneCard(query.id(), null, null, R.string.scene_pair_prices, null);
            var key = researchKey(query);
            WebEntry webEntry = savedResearch(key);
            var foundWeb = webEntry == null ? null : webEntry.result();
            var facts = foundWeb == null ? null : foundWeb.facts();
            if (query.code() != null) return new SceneCard(query.id(), query.code(), query.name(), R.string.scene_catalog, facts);
            if (query.candidates().isEmpty()) return new SceneCard(query.id(), null, null, R.string.scene_reading, facts);
            List<NameEntry> resolved = query.candidates().stream().map(names::get)
                .filter(entry -> entry != null).collect(java.util.stream.Collectors.toList());
            List<WearableClient.NameMatch> matched = resolved.stream().map(NameEntry::match)
                .filter(match -> match != null && match.code() != null).collect(java.util.stream.Collectors.toList());
            if (!matched.isEmpty() && matched.stream().map(WearableClient.NameMatch::code)
                    .map(BarcodeProbeAnalyzer::identity).distinct().count() == 1) {
                var match = matched.get(0);
                var matchingFacts = facts != null && (facts.code() != null
                    ? PackageTracks.sameCode(match.code(), facts.code())
                    : match.name().equalsIgnoreCase(facts.name())) ? facts : null;
                return new SceneCard(query.id(), match.code(), match.name(), R.string.scene_catalog, matchingFacts);
            }
            int state = resolved.size() < query.candidates().size() ? R.string.scene_catalog
                : resolved.stream().anyMatch(entry -> !entry.available())
                    ? R.string.scene_search_unavailable : R.string.scene_unmatched;
            boolean ambiguous = resolved.stream().anyMatch(entry -> entry.match() != null && entry.match().code() == null);
            if (state == R.string.scene_unmatched && !ambiguous && matched.isEmpty() && facts != null && facts.code() != null) {
                return new SceneCard(query.id(), facts.code(), facts.name(), R.string.scene_catalog, facts);
            }
            if (webPending.contains(key)) state = R.string.scene_web_searching;
            else if (state == R.string.scene_unmatched && webUnconfigured) state = R.string.scene_web_unconfigured;
            else if (webEntry != null && (foundWeb == null || "unavailable".equals(foundWeb.status()))) {
                state = R.string.scene_web_unavailable;
            }
            return new SceneCard(query.id(), null, null, state, facts);
        }).collect(java.util.stream.Collectors.toList());
    }

    void details(List<String> codes, Consumer<String> result) {
        if (codes.isEmpty() || !session.isPaired()) {
            result.accept(context.getString(R.string.market_unavailable));
            return;
        }
        List<String> sections = new ArrayList<>();
        for (int index = 0; index < codes.size(); index++) sections.add(null);
        for (int index = 0; index < codes.size(); index++) {
            int position = index;
            String code = codes.get(index);
            session.lookup(code, true, data -> {
                String section = data == null ? context.getString(R.string.market_lookup_failed, code)
                    : codes.size() == 1 ? describe(data) : comparisonSummary(data);
                sections.set(position, section);
                if (!sections.contains(null)) result.accept(String.join("\n\n", sections));
            });
        }
    }

    void cheapest(String code, Consumer<String> result) {
        session.lookup(code, false, data -> {
            WearableClient.Offer offer = data == null ? null : data.recentOffer();
            if (offer == null) {
                int message = data == null || !data.available()
                    ? R.string.market_unavailable : R.string.market_no_offers;
                result.accept(context.getString(message));
            } else {
                result.accept(context.getString(R.string.voice_price, format(offer.price()), offer.chain(), offer.branch()));
            }
        });
    }

    void reset() {
        generation++;
        pending.clear();
        cache.clear();
        names.clear();
        identifying = false;
        webGeneration++;
        web.clear();
        webPending.clear();
        webUnconfigured = false;
        sceneListener = null;
        latestQueries = List.of();
    }

    private void request(String code) {
        int requestGeneration = generation;
        session.lookup(code, true, found -> {
            if (requestGeneration != generation) return;
            pending.remove(code);
            long lifetime = found != null && found.available() ? SUCCESS_TTL_MS : RETRY_MS;
            if (cache.size() >= CACHE_LIMIT && !cache.containsKey(code)) {
                cache.remove(cache.keySet().iterator().next());
            }
            cache.put(code, new Entry(found, SystemClock.elapsedRealtime() + lifetime));
            maybeResearch(latestQueries);
            notifyScene();
            redraw.run();
        });
    }

    private String comparisonSummary(WearableClient.Lookup data) {
        String name = productName(data);
        WearableClient.Offer offer = data.recentOffer();
        if (!data.available()) return name + "\n" + context.getString(R.string.market_unavailable);
        if (offer == null) return context.getString(R.string.market_no_fresh, name);
        var text = new StringBuilder(name).append("\n")
            .append(context.getString(R.string.voice_price, format(offer.price()), offer.chain(), offer.branch()));
        for (String unit : List.of("per_100g", "per_l", "per_kg")) {
            String amount = offer.units().get(unit);
            if (amount == null) continue;
            int resource = unit.equals("per_100g") ? R.string.unit_100g
                : unit.equals("per_l") ? R.string.unit_l : R.string.unit_kg;
            text.append("\n").append(context.getString(resource, format(amount)));
            break;
        }
        String publication = offer.publishedAt();
        if (publication != null) text.append("\n")
            .append(context.getString(R.string.market_published, publication));
        return text.toString();
    }

    private String productName(WearableClient.Lookup data) {
        String name = data.product() == null ? null : data.product().name();
        if (name == null && !data.offers().isEmpty()) name = data.offers().get(0).name();
        return name == null ? data.code() : name;
    }

    private String describe(WearableClient.Lookup data) {
        WearableClient.Product product = data.product();
        StringBuilder text = new StringBuilder(productName(data));
        if (!data.city().isBlank()) text.append("\n").append(data.city());
        if (!data.available()) text.append("\n").append(context.getString(R.string.market_unavailable));
        else if (data.offers().isEmpty()) text.append("\n").append(context.getString(R.string.market_no_offers));
        for (WearableClient.Offer offer : data.offers().subList(0, Math.min(3, data.offers().size()))) {
            String freshness = switch (offer.freshness()) {
                case "fresh" -> context.getString(R.string.market_fresh);
                case "stale" -> context.getString(R.string.market_stale);
                default -> context.getString(R.string.market_time_unknown);
            };
            String provider = "official".equals(offer.source()) ? context.getString(R.string.market_official)
                : offer.source();
            text.append("\n\n").append(offer.chain()).append(" · ").append(offer.branch()).append("\n")
                .append(format(offer.price())).append(" · ").append(freshness).append("\n").append(provider);
            if (offer.publishedAt() != null) text.append("\n")
                .append(context.getString(R.string.market_published, offer.publishedAt()));
            if (offer.updatedAt() != null) text.append("\n")
                .append(context.getString(R.string.market_updated, offer.updatedAt()));
            offer.units().forEach((unit, amount) -> {
                int label = switch (unit) {
                    case "per_100g" -> R.string.unit_100g;
                    case "per_kg" -> R.string.unit_kg;
                    case "per_l" -> R.string.unit_l;
                    default -> 0;
                };
                if (label != 0) text.append("\n").append(context.getString(label, format(amount)));
            });
            if (offer.promotion() != null) text.append("\n")
                .append(context.getString(R.string.market_promo, offer.promotion()));
        }
        text.append("\n\n").append(context.getString(R.string.market_facts));
        if (product != null) {
            if (product.ingredients() != null) text.append("\n")
                .append(context.getString(R.string.market_ingredients, product.ingredients()));
            if (!product.allergens().isEmpty()) text.append("\n")
                .append(context.getString(R.string.market_allergens, String.join(", ", product.allergens())));
            if (!product.traces().isEmpty()) text.append("\n")
                .append(context.getString(R.string.market_traces, String.join(", ", product.traces())));
            if (!product.nutrition().isEmpty()) {
                text.append("\n").append(context.getString(R.string.market_nutrition));
                product.nutrition().forEach((field, value) -> text.append("\n").append(field).append(" · ").append(value));
            }
        }
        if (product == null || product.allergens().isEmpty()) text.append("\n")
            .append(context.getString(R.string.market_allergen_unknown));
        return text.toString();
    }

    private String format(String amount) {
        return money.format(new BigDecimal(amount));
    }
}
