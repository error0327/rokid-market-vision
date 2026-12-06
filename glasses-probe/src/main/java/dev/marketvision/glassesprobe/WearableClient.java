package dev.marketvision.glassesprobe;

import dev.marketvision.link.RelayProtocol;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class WearableClient {
    private static final String ROOT = "/v1/wearable";
    private record Transport(boolean required, PhoneHotspot link) {}
    private volatile Transport transport = new Transport(false, null);

    void useHotspot(boolean required, PhoneHotspot link) {
        transport = new Transport(required, link);
    }

    static final class HttpError extends IOException {
        final int status;

        HttpError(int status) {
            super("Market service status " + status);
            this.status = status;
        }
    }

    record Pairing(String code, String token, int expiresIn) {}
    record NameMatch(String code, String name) {}
    record Rating(double value, double outOf, int count) {}
    record WebFacts(String name, String description, String source, String url, Rating rating, String code) {}
    record Research(String status, WebFacts facts) {}
    record Offer(String name, String price, String chain, String branch, String source, String publishedAt,
                 String updatedAt, String freshness, Map<String, String> units, String promotion) {}
    record Product(String name, String quantity, String ingredients, List<String> allergens, List<String> traces,
                   Map<String, String> nutrition, String sourceUrl, String imageUrl) {}
    record Lookup(String code, String city, List<Offer> offers, Product product, boolean available) {
        Offer recentOffer() {
            return offers.stream().filter(offer -> "fresh".equals(offer.freshness())).findFirst().orElse(null);
        }
    }

    Pairing start() throws IOException, JSONException {
        JSONObject response = directRequest("POST", "/pairings", null, null);
        return new Pairing(response.getString("code"), response.getString("token"),
            response.getInt("expires_in"));
    }

    boolean paired(String token) throws IOException, JSONException {
        return directRequest("GET", "/session", token, null).getBoolean("paired");
    }

    String pairWithPhone(PhoneHotspot link, String code) throws IOException, JSONException {
        String token = fromPhone(link.exchange(new RelayProtocol.Request("POST", "/pair", code, "")))
            .getString("token");
        if (!RelayProtocol.credential(token) ||
                !fromPhone(link.exchange(new RelayProtocol.Request("GET", "/session", token, ""))).getBoolean("paired")) {
            throw new IOException("Phone did not confirm pairing");
        }
        return token;
    }

    private static JSONObject fromPhone(RelayProtocol.Response response) throws IOException, JSONException {
        if (response.status() == 204) return new JSONObject();
        if (response.status() != 200) throw new HttpError(response.status());
        return new JSONObject(response.body());
    }

    void publishActivity(String token, JSONArray events) throws IOException, JSONException {
        request("POST", "/activity", token, new JSONObject().put("events", events));
    }

    void revoke(String token) throws IOException, JSONException {
        request("DELETE", "/session", token);
    }

    Map<String, NameMatch> identify(String token, List<String> names) throws IOException, JSONException {
        JSONObject body = new JSONObject().put("names", new JSONArray(names));
        JSONObject reply = request("POST", "/identify", token, body);
        JSONArray matches = reply.getJSONArray("matches");
        Map<String, NameMatch> result = new TreeMap<>();
        for (int index = 0; index < matches.length(); index++) {
            JSONObject row = matches.getJSONObject(index);
            int input = row.getInt("index");
            String code = row.getString("code");
            if (input >= 0 && input < names.size() && code.matches("[0-9]{14}")) {
                result.put(names.get(input), new NameMatch(code, row.getString("name")));
            }
        }
        JSONArray ambiguous = reply.optJSONArray("ambiguous");
        for (int index = 0; ambiguous != null && index < ambiguous.length(); index++) {
            int input = ambiguous.getInt(index);
            if (input >= 0 && input < names.size()) result.put(names.get(input), new NameMatch(null, null));
        }
        return result;
    }

    Research research(String token, String title, String code) throws IOException, JSONException {
        JSONObject body = new JSONObject().put("title", title).put("code", code);
        JSONObject response = request("POST", "/research", token, body);
        JSONObject product = response.optJSONObject("product");
        WebFacts facts = null;
        if (product != null) {
            JSONObject rating = product.optJSONObject("rating");
            Rating score = rating == null ? null : new Rating(rating.getDouble("value"),
                rating.getDouble("out_of"), rating.getInt("count"));
            facts = new WebFacts(product.getString("name"), product.getString("description"),
                product.getString("source"), product.getString("url"), score, value(product, "code"));
        }
        return new Research(response.getString("status"), facts);
    }

    Lookup lookup(String token, String code, boolean details) throws IOException, JSONException {
        if (!code.matches("[0-9]{8,14}")) throw new IOException("Invalid retail barcode");
        JSONObject response = request("GET", "/lookup/" + code + "?details=" + details, token);
        if (!code.equals(response.getString("code"))) throw new IOException("Lookup returned another barcode");
        JSONObject market = response.optJSONObject("market");
        List<Offer> offers = new ArrayList<>();
        if (market != null) {
            JSONArray rows = market.getJSONArray("offers");
            for (int index = 0; index < rows.length(); index++) {
                JSONObject row = rows.getJSONObject(index);
                offers.add(new Offer(value(row, "name"), row.getString("price"), row.getString("chain"),
                    row.getString("branch"), row.getString("source"), value(row, "published_at"),
                    value(row, "price_updated_at"), row.getString("freshness"),
                    fields(row.optJSONObject("unit_prices")), value(row, "promotion")));
            }
        }
        JSONObject facts = response.optJSONObject("product");
        Product product = facts == null ? null : new Product(value(facts, "name"),
            value(facts, "quantity"), value(facts, "ingredients"), strings(facts.optJSONArray("allergens")),
            strings(facts.optJSONArray("traces")),
            fields(facts.optJSONObject("nutrition")), value(facts, "source_url"), value(facts, "image_url"));
        return new Lookup(code, response.getString("city"), List.copyOf(offers), product, market != null);
    }

    private JSONObject request(String method, String path, String token) throws IOException, JSONException {
        return request(method, path, token, null);
    }

    private JSONObject request(String method, String path, String token, JSONObject body)
            throws IOException, JSONException {
        Transport current = transport;
        if (!current.required()) return directRequest(method, path, token, body);
        if (current.link() == null) throw new IOException("Phone hotspot not connected");
        return fromPhone(current.link().exchange(new RelayProtocol.Request(method, path, token,
            body == null ? "" : body.toString())));
    }

    private JSONObject directRequest(String method, String path, String token, JSONObject body)
            throws IOException, JSONException {
        if (BuildConfig.API_URL.isBlank()) throw new IOException("Market service is unconfigured");
        String base = BuildConfig.API_URL.replaceFirst("/+$", "");
        HttpURLConnection socket = (HttpURLConnection) URI.create(base + ROOT + path).toURL().openConnection();
        try {
            socket.setRequestMethod(method);
            socket.setConnectTimeout(5_000);
            socket.setReadTimeout(12_000);
            socket.setInstanceFollowRedirects(false);
            socket.setRequestProperty("Accept", "application/json");
            if (token != null) socket.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                socket.setDoOutput(true);
                socket.setRequestProperty("Content-Type", "application/json");
                socket.setFixedLengthStreamingMode(data.length);
                try (var output = socket.getOutputStream()) {
                    output.write(data);
                }
            }
            int status = socket.getResponseCode();
            if (status == 204) return new JSONObject();
            if (status != 200 && status != 201) throw new HttpError(status);
            try (InputStream input = socket.getInputStream()) {
                var data = new ByteArrayOutputStream();
                byte[] buffer = new byte[4_096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (data.size() + count > 1_048_576) throw new IOException("Market response exceeds limit");
                    data.write(buffer, 0, count);
                }
                return new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            socket.disconnect();
        }
    }

    private static String value(JSONObject data, String key) {
        return data.isNull(key) ? null : data.optString(key, null);
    }

    private static Map<String, String> fields(JSONObject source) throws JSONException {
        Map<String, String> result = new TreeMap<>();
        if (source != null) {
            var keys = source.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                result.put(key, source.getString(key));
            }
        }
        return result;
    }

    private static List<String> strings(JSONArray source) throws JSONException {
        List<String> result = new ArrayList<>();
        if (source != null) {
            for (int index = 0; index < source.length(); index++) result.add(source.getString(index));
        }
        return result;
    }
}
