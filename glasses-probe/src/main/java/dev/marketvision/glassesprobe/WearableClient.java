package dev.marketvision.glassesprobe;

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
    record WebFacts(String name, String description, String source, String url, Rating rating) {}
    record Research(String status, WebFacts facts) {}
    record Offer(String name, String price, String chain, String branch, String source, String publishedAt,
                 String updatedAt, String freshness, Map<String, String> units, String promotion) {}
    record Product(String name, String ingredients, List<String> allergens, List<String> traces,
                   Map<String, String> nutrition) {}
    record Lookup(String code, String city, List<Offer> offers, Product product, boolean available) {
        Offer recentOffer() {
            return offers.stream().filter(offer -> "fresh".equals(offer.freshness())).findFirst().orElse(null);
        }
    }

    Pairing start() throws IOException, JSONException {
        JSONObject response = request("POST", "/pairings", null);
        return new Pairing(response.getString("code"), response.getString("token"),
            response.getInt("expires_in"));
    }

    boolean paired(String token) throws IOException, JSONException {
        return request("GET", "/session", token).getBoolean("paired");
    }

    void revoke(String token) throws IOException, JSONException {
        request("DELETE", "/session", token);
    }

    Map<String, NameMatch> identify(String token, List<String> names) throws IOException, JSONException {
        JSONObject body = new JSONObject().put("names", new JSONArray(names));
        JSONArray matches = request("POST", "/identify", token, body).getJSONArray("matches");
        Map<String, NameMatch> result = new TreeMap<>();
        for (int index = 0; index < matches.length(); index++) {
            JSONObject row = matches.getJSONObject(index);
            int input = row.getInt("index");
            String code = row.getString("code");
            if (input >= 0 && input < names.size() && code.matches("[0-9]{14}")) {
                result.put(names.get(input), new NameMatch(code, row.getString("name")));
            }
        }
        return result;
    }

    Research research(String token, String title) throws IOException, JSONException {
        JSONObject response = request("POST", "/research", token, new JSONObject().put("title", title));
        JSONObject product = response.optJSONObject("product");
        WebFacts facts = null;
        if (product != null) {
            JSONObject rating = product.optJSONObject("rating");
            Rating score = rating == null ? null : new Rating(rating.getDouble("value"),
                rating.getDouble("out_of"), rating.getInt("count"));
            facts = new WebFacts(product.getString("name"), product.getString("description"),
                product.getString("source"), product.getString("url"), score);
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
            value(facts, "ingredients"), strings(facts.optJSONArray("allergens")), strings(facts.optJSONArray("traces")),
            fields(facts.optJSONObject("nutrition")));
        return new Lookup(code, response.getString("city"), List.copyOf(offers), product, market != null);
    }

    private JSONObject request(String method, String path, String token) throws IOException, JSONException {
        return request(method, path, token, null);
    }

    private JSONObject request(String method, String path, String token, JSONObject body)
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
