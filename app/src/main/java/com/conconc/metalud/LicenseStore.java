package com.conconc.metalud;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.webkit.CookieManager;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import org.json.JSONObject;

/** Device-local install vouchers. Only a completed PackageInstaller session
 * can activate a voucher; the APK's original signing certificate is checked
 * by Android and independently by Metalud's server. */
final class LicenseStore {
    static final String AUTHORITY = "com.conconc.metalud.licensing";
    static final String ORIGIN = "https://metalud-accounts.connorcross212.workers.dev";
    static final String KEY = "metalud_install_license_v1";
    private static final String PREFS = "metalud_licences_v1";
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    static synchronized KeyStore signingKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(KEY)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build());
            generator.generateKeyPair();
            store.load(null);
        }
        return store;
    }
    static String to64(byte[] bytes) { return Base64.encodeToString(bytes, Base64.NO_WRAP); }
    static String hex(byte[] bytes) { StringBuilder b=new StringBuilder(); for(byte x:bytes)b.append(String.format(java.util.Locale.ROOT,"%02x",x&255));return b.toString(); }
    static PackageInfo info(Context c, String pkg) throws Exception {
        return c.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
    }
    static String signer(PackageInfo info) throws Exception {
        Signature[] sigs=info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        if(sigs==null||sigs.length!=1)throw new IOException("Only single-signer APKs are supported");
        return hex(MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray()));
    }
    static boolean protectedGame(Context c,String pkg) {
        try {
            android.content.pm.ApplicationInfo info=c.getPackageManager().getApplicationInfo(pkg,PackageManager.GET_META_DATA);
            return info.metaData!=null&&info.metaData.getBoolean("com.metalud.REQUIRE_INSTALL",false);
        } catch(Exception e){return false;}
    }
    static boolean fromMetalud(Context c, String pkg) {
        try {
            PackageManager pm=c.getPackageManager();
            if(Build.VERSION.SDK_INT>=30) {
                android.content.pm.InstallSourceInfo source=pm.getInstallSourceInfo(pkg);
                return c.getPackageName().equals(source.getInstallingPackageName()) || c.getPackageName().equals(source.getInitiatingPackageName());
            }
            return c.getPackageName().equals(pm.getInstallerPackageName(pkg));
        } catch(Exception e) { return false; }
    }
    // Record the precise release only after Android confirms a successful install.
    // lastUpdateTime invalidates the marker if someone later sideloads a different APK.
    static void pending(Context c, int id, String pkg, String release, long version) {
        if(pkg.equals(c.getPackageName()))return;
        SharedPreferences.Editor edit=prefs(c).edit().putString("pending:"+id,pkg);
        if(release!=null && release.matches("[a-f0-9]{64}") && version>0) {
            try {
                JSONObject record=new JSONObject().put("release",release).put("version",version);
                edit.putString("release-pending:"+id,record.toString());
            } catch(Exception ignored) {}
        } else edit.remove("release-pending:"+id);
        edit.commit();
    }
    static boolean isCurrentRelease(Context c,String pkg,String release) {
        if(release==null || !release.matches("[a-f0-9]{64}"))return false;
        try {
            String data=prefs(c).getString("release-installed:"+pkg,null);
            if(data==null)return false;
            JSONObject r=new JSONObject(data);
            PackageInfo i=c.getPackageManager().getPackageInfo(pkg,0);
            return release.equals(r.optString("release")) && i.getLongVersionCode()==r.optLong("version")
                && i.lastUpdateTime==r.optLong("installed");
        }catch(Exception ignored){return false;}
    }
    static void failed(Context c, int id) {
        prefs(c).edit().remove("pending:"+id).remove("release-pending:"+id).apply();
    }
    static void installed(Context c, int id, String pkg) {
        if(pkg==null || !pkg.equals(prefs(c).getString("pending:"+id,"")))return;
        String releaseData=prefs(c).getString("release-pending:"+id,null);
        prefs(c).edit().remove("pending:"+id).remove("release-pending:"+id).remove("release-installed:"+pkg).commit();
        if(releaseData!=null)try {
            JSONObject record=new JSONObject(releaseData);
            PackageInfo actual=c.getPackageManager().getPackageInfo(pkg,0);
            if(record.optLong("version")==actual.getLongVersionCode()) {
                record.put("installed",actual.lastUpdateTime);
                prefs(c).edit().putString("release-installed:"+pkg,record.toString()).commit();
            }
        }catch(Exception ignored){}
        try {
            if(!protectedGame(c,pkg)||!fromMetalud(c,pkg))return;
            PackageInfo i=info(c,pkg);
            JSONObject install=new JSONObject();
            install.put("version",i.getLongVersionCode());install.put("signer",signer(i));install.put("installed",i.lastUpdateTime);
            // Keep an unfinished activation, so an offline or transient server
            // failure can be retried from Metalud without reinstalling.
            prefs(c).edit().putString("installed:"+pkg,install.toString()).remove("receipt:"+pkg).commit();
            activate(c,pkg);
        } catch(Exception ignored) { }
    }
    static JSONObject validInstall(Context c,String pkg) throws Exception {
        String data=prefs(c).getString("installed:"+pkg,null);
        if(data==null || !protectedGame(c,pkg) || !fromMetalud(c,pkg))return null;
        JSONObject install=new JSONObject(data);PackageInfo i=info(c,pkg);
        if(i.lastUpdateTime!=install.optLong("installed")||i.getLongVersionCode()!=install.optLong("version")||!signer(i).equals(install.optString("signer")))return null;
        return install;
    }
    static void activate(Context c,String pkg) throws Exception {
        JSONObject install=validInstall(c,pkg);
        if(install==null)return;
        KeyStore key=signingKey();
        String pub=to64(key.getCertificate(KEY).getPublicKey().getEncoded());
        String cookie=CookieManager.getInstance().getCookie(ORIGIN);
        if(cookie==null||!cookie.contains("__Host-metalud_session="))return;
        String csrf=null;for(String part:cookie.split(";")){String v=part.trim();if(v.startsWith("__Host-metalud_csrf="))csrf=v.substring("__Host-metalud_csrf=".length());}
        // The CSRF value is provided by /api/me when the WebView has no cookie yet.
        if(csrf==null) {
            JSONObject me=request("/api/me",cookie,null);csrf=me.optString("csrf");
            if(csrf.isEmpty())return;cookie+="; __Host-metalud_csrf="+csrf;
        }
        JSONObject body=new JSONObject();
        body.put("package",pkg);body.put("version",install.getLong("version"));body.put("signer",install.getString("signer"));body.put("deviceKey",pub);body.put("csrf",csrf);
        JSONObject response=request("/api/license/issue",cookie,body);
        String receipt=response.optString("receipt");
        if(!receipt.isEmpty()&&receipt.length()<10000&&validInstall(c,pkg)!=null)prefs(c).edit().putString("receipt:"+pkg,receipt).commit();
    }
    static void retryPending(Context c) {
        int count=0;
        for(String key:prefs(c).getAll().keySet())if(key.startsWith("installed:")&&count<6){
            String pkg=key.substring(10);if(prefs(c).getString("receipt:"+pkg,null)!=null)continue;
            count++;try{activate(c,pkg);}catch(Exception ignored){}
        }
    }
    static String receipt(Context c,String pkg) throws Exception {
        if(validInstall(c,pkg)==null)return null;
        return prefs(c).getString("receipt:"+pkg,null);
    }
    static String prove(String nonce,String receipt) throws Exception {
        KeyStore k=signingKey();java.security.Signature s=java.security.Signature.getInstance("SHA256withRSA");
        s.initSign((PrivateKey)k.getKey(KEY,null));s.update(("MetaludLicense/1:"+nonce+":"+hex(MessageDigest.getInstance("SHA-256").digest(receipt.getBytes(StandardCharsets.UTF_8)))).getBytes(StandardCharsets.UTF_8));
        return to64(s.sign());
    }
    private static JSONObject request(String path,String cookie,JSONObject body) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(ORIGIN+path).openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(10000);c.setReadTimeout(25000);
        c.setRequestProperty("Cookie",cookie);c.setRequestProperty("User-Agent","Metalud-License");
        try {
            if(body!=null){c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("Origin",ORIGIN);try(OutputStream o=c.getOutputStream()){o.write(body.toString().getBytes(StandardCharsets.UTF_8));}}
            if(c.getResponseCode()!=200)throw new IOException("Activation request rejected");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream b=new ByteArrayOutputStream()){byte[] buffer=new byte[2048];int n;while((n=in.read(buffer))>0){b.write(buffer,0,n);if(b.size()>65536)throw new IOException("Activation response too large");}return new JSONObject(new String(b.toByteArray(),StandardCharsets.UTF_8));}
        } finally {c.disconnect();}
    }
}

