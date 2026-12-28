package com.ultron.alerts;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Read-only calls to ServiceDesk Plus Cloud through Zoho OAuth (Self Client). */
public final class Sdp {
    public static final String TEAMS = "[\"IT Helpdesk Hardware Team\",\"IT Helpdesk Applications Team\",\"IT Network\"]";

    /** Open / On Hold requests with no technician in the three teams. */
    public static final String Q_UNASSIGNED = "{\"row_count\":100,\"sort_fields\":[{\"field\":\"created_time\",\"order\":\"desc\"}],"
            + "\"fields_required\":[\"display_id\",\"subject\",\"group\",\"created_time\",\"priority\",\"status\",\"requester\"],"
            + "\"search_criteria\":[{\"field\":\"status.name\",\"condition\":\"is\",\"values\":[\"Open\",\"On Hold\"],\"logical_operator\":\"and\"},"
            + "{\"field\":\"technician\",\"condition\":\"is\",\"logical_operator\":\"and\"},"
            + "{\"field\":\"group.name\",\"condition\":\"is\",\"values\":" + TEAMS + ",\"logical_operator\":\"and\"}]}";

    /** Requests created in the last 24 hours in the three teams. */
    public static final String Q_NEW = "{\"row_count\":100,\"sort_fields\":[{\"field\":\"created_time\",\"order\":\"desc\"}],"
            + "\"fields_required\":[\"display_id\",\"subject\",\"created_time\",\"status\",\"priority\",\"group\",\"requester\",\"technician\"],"
            + "\"search_criteria\":[{\"field\":\"group.name\",\"condition\":\"is\",\"values\":" + TEAMS + ",\"logical_operator\":\"and\"},"
            + "{\"field\":\"created_time\",\"condition\":\"is\",\"value\":\"$(last_24_hours)\",\"logical_operator\":\"and\"}]}";

    /** My Open / On Hold requests in the three teams. */
    public static final String Q_MINE = "{\"row_count\":100,\"sort_fields\":[{\"field\":\"created_time\",\"order\":\"desc\"}],"
            + "\"fields_required\":[\"display_id\",\"subject\",\"status\",\"priority\",\"group\",\"requester\",\"created_time\",\"due_by_time\",\"is_overdue\"],"
            + "\"search_criteria\":[{\"field\":\"status.name\",\"condition\":\"is\",\"values\":[\"Open\",\"On Hold\"],\"logical_operator\":\"and\"},"
            + "{\"field\":\"technician\",\"condition\":\"is\",\"value\":\"$(current_user)\",\"logical_operator\":\"and\"},"
            + "{\"field\":\"group.name\",\"condition\":\"is\",\"values\":" + TEAMS + ",\"logical_operator\":\"and\"}]}";

    public static class SdpException extends Exception {
        public final boolean auth;
        public SdpException(String m, boolean auth) { super(m); this.auth = auth; }
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    private static JSONObject tokenCall(String form) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(Store.ACCOUNTS + "/oauth/v2/token").openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream o = c.getOutputStream()) { o.write(form.getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        String body = readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
        c.disconnect();
        JSONObject j = body.isEmpty() ? new JSONObject() : new JSONObject(body);
        if (j.has("error")) throw new SdpException("Zoho sign-in: " + j.optString("error"), true);
        if (code >= 400) throw new SdpException("Zoho sign-in failed (HTTP " + code + ")", true);
        return j;
    }

    /** Swap the one-time Self Client code for a long-lived refresh token. */
    public static void connect(Store s, String clientId, String secret, String grantCode) throws Exception {
        JSONObject j = tokenCall("grant_type=authorization_code&client_id=" + enc(clientId) + "&client_secret=" + enc(secret) + "&code=" + enc(grantCode));
        String refresh = j.optString("refresh_token", "");
        if (refresh.isEmpty()) throw new SdpException("Zoho did not return a refresh token. Generate a new code and try again.", true);
        s.put("client_id", clientId);
        s.put("client_secret", secret);
        s.put("refresh", refresh);
        s.put("access", j.optString("access_token", ""));
        s.putLong("access_exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000L);
    }

    private static synchronized String token(Store s, boolean forceNew) throws Exception {
        if (!s.connected()) throw new SdpException("Not connected to ServiceDesk Plus.", true);
        if (!forceNew && !s.get("access").isEmpty() && System.currentTimeMillis() < s.getLong("access_exp") - 120000) return s.get("access");
        JSONObject j = tokenCall("grant_type=refresh_token&client_id=" + enc(s.get("client_id")) + "&client_secret=" + enc(s.get("client_secret")) + "&refresh_token=" + enc(s.get("refresh")));
        String a = j.optString("access_token", "");
        if (a.isEmpty()) throw new SdpException("Zoho did not return an access token.", true);
        s.put("access", a);
        s.putLong("access_exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000L);
        return a;
    }

    private static JSONObject get(Store s, String path) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection c = (HttpURLConnection) new URL(Store.SDP_BASE + "/api/v3/" + path).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestProperty("Accept", "application/vnd.manageengine.sdp.v3+json");
            c.setRequestProperty("Authorization", "Zoho-oauthtoken " + token(s, attempt > 0));
            int code = c.getResponseCode();
            String body = readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
            c.disconnect();
            if (code == 401 && attempt == 0) continue;
            if (code >= 400) throw new SdpException("ServiceDesk Plus error (HTTP " + code + ")", code == 401 || code == 403);
            return new JSONObject(body);
        }
        throw new SdpException("ServiceDesk Plus refused the sign-in.", true);
    }

    public static JSONArray list(Store s, String listInfo) throws Exception {
        String input = "{\"list_info\":" + listInfo + "}";
        JSONObject j = get(s, "requests?input_data=" + enc(input));
        JSONArray a = j.optJSONArray("requests");
        return a == null ? new JSONArray() : a;
    }

    public static JSONObject request(Store s, String id) throws Exception {
        JSONObject j = get(s, "requests/" + id);
        JSONObject r = j.optJSONObject("request");
        return r == null ? new JSONObject() : r;
    }

    // ---- small field helpers ----
    public static String name(JSONObject r, String field) {
        JSONObject o = r.optJSONObject(field);
        return o == null ? "" : o.optString("name", "");
    }

    public static String num(JSONObject r) { return r.optString("display_id", r.optString("id", "")); }

    public static long time(JSONObject r, String field) {
        JSONObject o = r.optJSONObject(field);
        if (o == null) return 0L;
        try { return Long.parseLong(o.optString("value", "0")); } catch (NumberFormatException e) { return 0L; }
    }

    public static String team(String group) {
        if ("IT Helpdesk Hardware Team".equals(group)) return "IT Hardware";
        if ("IT Helpdesk Applications Team".equals(group)) return "IT Applications";
        if ("IT Network".equals(group)) return "IT Network";
        return group.isEmpty() ? "your teams" : group;
    }

    /** "341002" -> "3 4 1 0 0 2" so the voice reads digits. */
    public static String digits(String n) {
        StringBuilder b = new StringBuilder();
        for (char ch : n.toCharArray()) { if (b.length() > 0) b.append(' '); b.append(ch); }
        return b.toString();
    }
}
