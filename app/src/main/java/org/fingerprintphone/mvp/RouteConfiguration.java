package org.fingerprintphone.mvp;

import android.net.InetAddresses;

import org.json.JSONObject;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;

/** Persisted Clash double-hop route configuration (100% compatible with existing stored JSON). */
final class RouteConfiguration {
    final ClashRoute clash;
    final URI probeUri;
    final InetAddress expectedEgress;
    final Binding binding;

    private RouteConfiguration(ClashRoute clash, URI probeUri, InetAddress expectedEgress, Binding binding) {
        this.clash = clash;
        this.probeUri = probeUri;
        this.expectedEgress = expectedEgress;
        this.binding = binding;
    }

    static RouteConfiguration fromClash(ClashRoute clash) {
        return fromClash(clash, null);
    }

    static RouteConfiguration fromClash(ClashRoute clash, Binding binding) {
        String endpoint = clash.expectedEgress instanceof Inet6Address ? "api6.ipify.org" : "api.ipify.org";
        return new RouteConfiguration(clash, URI.create("https://" + endpoint + "/?format=json"),
                clash.expectedEgress, binding);
    }

    static RouteConfiguration fromJson(String plaintext) throws Exception {
        return parseJson(new JSONObject(plaintext), false);
    }

    static RouteConfiguration fromStoredJson(String plaintext) throws Exception {
        return parseJson(new JSONObject(plaintext), true);
    }

    private static RouteConfiguration parseJson(JSONObject json, boolean fromStore) throws Exception {
        if (!json.has("clash")) {
            throw new IllegalArgumentException("Only Clash double-hop routes are supported.");
        }
        Binding binding = fromStore && json.has("binding") ? Binding.fromJson(json.getJSONObject("binding")) : null;
        return fromClash(ClashRoute.fromJson(json.getJSONObject("clash")), binding);
    }

    JSONObject toJson() throws Exception {
        return new JSONObject().put("clash", clash.toJson());
    }

    JSONObject toStoredJson() throws Exception {
        JSONObject record = new JSONObject().put("clash", clash.toStoredJson());
        if (binding != null) record.put("binding", binding.toJson());
        return record;
    }

    record Binding(String environmentId, String subscriptionId, String fixedExitId,
                   String subscriptionName, String fixedExitName) {
        Binding {
            if (!"personal-chatgpt".equals(environmentId) || !validId(subscriptionId) || !validId(fixedExitId)
                    || !validLabel(subscriptionName) || !validLabel(fixedExitName)) {
                throw new IllegalArgumentException("Invalid personal route binding");
            }
        }

        private static boolean validId(String value) {
            return value != null && value.matches("[a-zA-Z0-9_-]{1,96}");
        }

        private static boolean validLabel(String value) {
            return value != null && !value.isBlank() && value.length() <= 120
                    && value.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT);
        }

        private JSONObject toJson() throws Exception {
            return new JSONObject().put("environmentId", environmentId).put("subscriptionId", subscriptionId)
                    .put("fixedExitId", fixedExitId).put("subscriptionName", subscriptionName).put("fixedExitName", fixedExitName);
        }

        private static Binding fromJson(JSONObject value) throws Exception {
            return new Binding(value.getString("environmentId"), value.getString("subscriptionId"), value.getString("fixedExitId"),
                    value.getString("subscriptionName"), value.getString("fixedExitName"));
        }

        @Override public String toString() { return "Binding[personal]"; }
    }

    static InetAddress parseAddress(String text) {
        if (text.length() > 64 || text.contains("%")) {
            throw new IllegalArgumentException("Invalid numeric address");
        }
        InetAddress address = InetAddresses.parseNumericAddress(text);
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) {
            throw new IllegalArgumentException("Unusable address");
        }
        return address;
    }
}
