package com.jord.mutasireader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Iterator;
import java.util.List;

/** Login + baca/tulis Firebase lewat REST. Password gak pernah disimpan, cuma token login. */
public class Cloud implements Engine.Cloud {
    private static final String KEY = "AIzaSyAmbIuk7HfctFKsKEy4hn4AJ_WMh0-cN4M";
    private static final String DB = "https://mutasireader-jord-default-rtdb.asia-southeast1.firebasedatabase.app";

    private final SharedPreferences sp;
    private String idToken;
    private long exp = 0;

    public Cloud(Context c) { sp = c.getSharedPreferences("login", Context.MODE_PRIVATE); }

    public boolean loggedIn() { return sp.contains("refresh"); }
    public String email() { return sp.getString("email", ""); }
    public void logout() { sp.edit().clear().apply(); idToken = null; exp = 0; }

    public void login(String email, String pass) throws Exception {
        JSONObject b = new JSONObject().put("email", email).put("password", pass).put("returnSecureToken", true);
        String r = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=" + KEY,
                "application/json", b.toString());
        JSONObject o = new JSONObject(r);
        idToken = o.getString("idToken");
        exp = System.currentTimeMillis() + 50 * 60000L;
        sp.edit().putString("refresh", o.getString("refreshToken")).putString("uid", o.getString("localId"))
                .putString("email", email).apply();
    }

    private synchronized String token() throws Exception {
        if (idToken != null && System.currentTimeMillis() < exp) return idToken;
        String ref = sp.getString("refresh", null);
        if (ref == null) throw new Exception("belum login");
        JSONObject o = new JSONObject(http("POST", "https://securetoken.googleapis.com/v1/token?key=" + KEY,
                "application/x-www-form-urlencoded",
                "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(ref, "UTF-8")));
        idToken = o.getString("id_token");
        exp = System.currentTimeMillis() + 50 * 60000L;
        sp.edit().putString("refresh", o.getString("refresh_token")).apply();
        return idToken;
    }

    private String db(String method, String path, String query, String body) throws Exception {
        return http(method, DB + "/users/" + sp.getString("uid", "") + "/" + path + ".json?auth=" + token() + query,
                "application/json", body);
    }

    private static String http(String method, String url, String type, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestMethod(method);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", type);
            c.getOutputStream().write(body.getBytes("UTF-8"));
        }
        int code;
        try { code = c.getResponseCode(); }
        catch (java.io.IOException e) { throw new Exception("sinyal jelek"); }
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            in.close();
        }
        String s = o.toString("UTF-8");
        if (code < 400) return s;
        if (s.contains("INVALID_LOGIN") || s.contains("INVALID_PASSWORD") || s.contains("EMAIL_NOT_FOUND"))
            throw new Exception("email atau password salah");
        if (s.contains("OPERATION_NOT_ALLOWED") || s.contains("CONFIGURATION_NOT_FOUND"))
            throw new Exception("Email/Password belum dinyalain di Firebase");
        if (s.contains("Permission denied")) throw new Exception("ditolak, cek Rules di Firebase");
        throw new Exception("error " + code);
    }

    // ===== dipakai Engine =====
    public String perintah() throws Exception {
        String s = db("GET", "perintah/id", "", null).trim();
        return s.equals("null") ? "" : s.replace("\"", "");
    }
    public void status(String state, String pesan, String cmd) throws Exception {
        JSONObject o = new JSONObject().put("state", state).put("pesan", pesan).put("perintahId", cmd)
                .put("hari", Parse.hari(Calendar.getInstance()))
                .put("lastSeen", new JSONObject().put(".sv", "timestamp"));
        db("PUT", "status", "", o.toString());
    }
    public void profil(String akun, Parse.Profil p) throws Exception {
        JSONObject o = new JSONObject().put("nama", p.nama == null ? p.hp : p.nama).put("hp", p.hp)
                .put("saldo", p.saldo).put("masuk", p.masuk).put("keluar", p.keluar);
        db("PUT", "akun/" + akun + "/profil", "", o.toString());
        db("PUT", "aktif", "", JSONObject.quote(akun));
    }
    public long lastTs(String akun) throws Exception {
        String s = db("GET", "akun/" + akun + "/lastTs", "", null).trim();
        return s.equals("null") ? -1 : Long.parseLong(s);
    }
    public void setLastTs(String akun, long ts) throws Exception {
        db("PUT", "akun/" + akun + "/lastTs", "", Long.toString(ts));
    }
    public List<Parse.Tx> since(String akun, long ts) throws Exception {
        String s = db("GET", "akun/" + akun + "/mutasi", "&orderBy=%22ts%22&startAt=" + ts, null).trim();
        List<Parse.Tx> out = new ArrayList<>();
        if (s.equals("null")) return out;
        JSONObject o = new JSONObject(s);
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            Parse.Tx t = new Parse.Tx();
            t.key = it.next();
            JSONObject v = o.getJSONObject(t.key);
            t.sig = v.optString("sig");
            t.ts = v.optLong("ts");
            out.add(t);
        }
        return out;
    }
    public void save(String akun, Parse.Tx t) throws Exception {
        JSONObject o = new JSONObject().put("id", t.id).put("tipe", t.tipe).put("nama", t.nama).put("judul", t.judul)
                .put("nominal", t.nominal).put("biaya", t.biaya).put("total", t.total).put("waktu", t.waktu)
                .put("tanggal", t.tanggal).put("hari", t.hari).put("ts", t.ts).put("sig", t.sig);
        db("PUT", "akun/" + akun + "/mutasi/" + t.key, "", o.toString());
    }
}
