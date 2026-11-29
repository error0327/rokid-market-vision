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
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class LensMarket {
    private static final int CACHE_LIMIT = 24;
    private static final long SUCCESS_TTL_MS = 30_000;
    private static final long RETRY_MS = 7_000;

    private record Entry(WearableClient.Lookup result, long expires) {}
    private record NameEntry(WearableClient.NameMatch match, long expires) {}
    record NamedProduct(String code, String name, HudCalibration.Point point) {}

    private final Context context;
    private final WearableSession session;
    private final Runnable redraw;
    private final Map<String, Entry> cache = new LinkedHashMap<>();
    private final Set<String> pending = new HashSet<>();
    private final Map<String, NameEntry> names = new LinkedHashMap<>();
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

    String label(String code, String knownName) {
        if (!session.isPaired()) return code;
        Entry saved = cache.get(code);
        if (saved == null || saved.expires() <= SystemClock.elapsedRealtime()) {
            if (pending.size() < 2 && pending.add(code)) request(code);
            return context.getString(R.string.market_searching, knownName == null ? code : knownName);
        }
        if (saved.result() == null || !saved.result().available()) {
            return context.getString(R.string.market_lookup_failed, knownName == null ? code : knownName);
        }
        WearableClient.Offer offer = saved.result().recentOffer();
        if (offer == null) {
            String name = saved.result().offers().stream().map(WearableClient.Offer::name)
                .filter(value -> value != null && !value.isBlank()).findFirst().orElse(knownName);
            return context.getString(R.string.market_no_fresh, name == null ? code : name);
        }
        String name = offer.name() == null ? code : offer.name();
        return context.getString(R.string.market_tag, bidi.unicodeWrap(format(offer.price())), bidi.unicodeWrap(name));
    }

    void identify(List<PackageTextAnalyzer.Reading> readings, Consumer<List<NamedProduct>> result) {
        long now = SystemClock.elapsedRealtime();
        names.values().removeIf(entry -> entry.expires() <= now);
        result.accept(knownProducts(readings));
        if (identifying || readings.isEmpty()) return;
        List<String> unknown = readings.stream().map(PackageTextAnalyzer.Reading::text)
            .distinct().filter(text -> !names.containsKey(text)).collect(java.util.stream.Collectors.toList());
        if (unknown.isEmpty()) return;
        identifying = true;
        int requestGeneration = generation;
        session.identify(unknown, found -> {
            if (requestGeneration != generation) return;
            identifying = false;
            long completed = SystemClock.elapsedRealtime();
            for (String text : unknown) {
                if (names.size() >= 64) names.remove(names.keySet().iterator().next());
                names.put(text, new NameEntry(found.get(text), completed + 15_000));
            }
            if (completed - now <= 750) result.accept(knownProducts(readings));
            redraw.run();
        });
    }

    private List<NamedProduct> knownProducts(List<PackageTextAnalyzer.Reading> readings) {
        List<NamedProduct> products = new ArrayList<>();
        Set<String> found = new HashSet<>();
        for (var reading : readings) {
            NameEntry entry = names.get(reading.text());
            if (entry == null || entry.match() == null) continue;
            var match = entry.match();
            if (found.add(match.code())) products.add(new NamedProduct(match.code(), match.name(), reading.center()));
        }
        return products;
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
    }

    private void request(String code) {
        int requestGeneration = generation;
        session.lookup(code, false, found -> {
            if (requestGeneration != generation) return;
            pending.remove(code);
            long lifetime = found != null && found.available() ? SUCCESS_TTL_MS : RETRY_MS;
            if (cache.size() >= CACHE_LIMIT && !cache.containsKey(code)) {
                cache.remove(cache.keySet().iterator().next());
            }
            cache.put(code, new Entry(found, SystemClock.elapsedRealtime() + lifetime));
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
