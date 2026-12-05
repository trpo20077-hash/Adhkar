package com.zainabali.haram;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import android.os.CancellationSignal;

import androidx.core.app.NotificationManagerCompat;
import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.exceptions.NoCredentialException;
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** إضافة حرم الأصلية: الأذان كمنبه حقيقي + تحديد الموقع + إعدادات الموثوقية */
@CapacitorPlugin(
    name = "HaramNative",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION })
    }
)
public class HaramNativePlugin extends Plugin {
    private LocationManager activeLm = null;
    private LocationListener activeLl = null;

    @Override
    protected void handleOnDestroy() {
        try { if (activeLm != null && activeLl != null) activeLm.removeUpdates(activeLl); } catch (Exception e) {}
        activeLm = null; activeLl = null;
        super.handleOnDestroy();
    }


    // ===================== الأذان =====================

    @PluginMethod
    public void scheduleAdhan(PluginCall call) {
        JSArray items = call.getArray("items", new JSArray());
        String mode = call.getString("mode", "alarm");
        AdhanScheduler.saveAndSchedule(getContext(), items.toString(), mode);
        JSObject r = new JSObject();
        r.put("exact", AdhanScheduler.canExact(getContext()));
        r.put("count", AdhanScheduler.count(getContext()));
        call.resolve(r);
    }

    @PluginMethod
    public void setTimesNotification(PluginCall call) {
        boolean on = call.getBoolean("on", false);
        JSArray days = call.getArray("days", new JSArray());
        TimesNotifier.save(getContext(), on, call.getString("city", ""), call.getString("tz", "Asia/Baghdad"), days.toString());
        call.resolve();
    }

    @PluginMethod
    public void testAdhan(PluginCall call) {
        int delay = call.getInt("delay", 0);
        String mode = call.getString("mode", AdhanScheduler.mode(getContext()));
        if (delay <= 0) {
            AdhanService.start(getContext(), "تجربة الأذان", "هكذا سيصلك الأذان في وقته", mode);
        } else {
            AdhanScheduler.scheduleTest(getContext(), System.currentTimeMillis() + delay * 1000L, mode);
        }
        call.resolve();
    }

    @PluginMethod
    public void stopAdhan(PluginCall call) {
        AdhanService.stop(getContext());
        call.resolve();
    }

    @PluginMethod
    public void hasAdhanFile(PluginCall call) {
        File f = AdhanService.adhanFile(getContext());
        JSObject r = new JSObject();
        r.put("ok", f.exists() && f.length() > 20000);
        r.put("size", f.exists() ? f.length() : 0);
        call.resolve(r);
    }

    private static final String GOOGLE_WEB_CLIENT_ID = "127696305611-hoi551h99i5lp8d46adk0v5oh13qtjnf.apps.googleusercontent.com";

    @PluginMethod
    public void downloadAdhan(final PluginCall call) {
        final String url = call.getString("url");
        if (!adhanUrlAllowed(url)) { call.reject("bad url"); return; }
        if (!ADHAN_BUSY.compareAndSet(false, true)) { call.reject("busy"); return; }
        new Thread(() -> {
            File dest = AdhanService.adhanFile(getContext());
            File tmp = new File(dest.getParentFile(), "adhan.tmp");
            HttpURLConnection con = null;
            try {
                con = (HttpURLConnection) new URL(url).openConnection();
                con.setConnectTimeout(15000);
                con.setReadTimeout(30000);
                con.setInstanceFollowRedirects(false);
                if (con.getResponseCode() != 200) throw new Exception("http " + con.getResponseCode());
                String ct = String.valueOf(con.getContentType()).toLowerCase(java.util.Locale.ROOT);
                if (!(ct.startsWith("audio/") || ct.startsWith("application/octet-stream") || ct.equals("null"))) throw new Exception("type");
                try (InputStream in = con.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n; long total = 0;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        total += n;
                        if (total > 30L * 1024 * 1024) throw new Exception("too big");
                    }
                }
                if (tmp.length() < 20000) throw new Exception("too small");
                if (!looksLikeAudio(tmp)) throw new Exception("not audio");
                if (Build.VERSION.SDK_INT >= 26) {
                    java.nio.file.Files.move(tmp.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } else {
                    File bak = new File(dest.getParentFile(), "adhan.bak");
                    if (dest.exists()) { bak.delete(); dest.renameTo(bak); }
                    if (!tmp.renameTo(dest)) { if (bak.exists()) bak.renameTo(dest); throw new Exception("rename"); }
                    bak.delete();
                }
                JSObject r = new JSObject();
                r.put("ok", true);
                r.put("size", dest.length());
                call.resolve(r);
            } catch (Exception e) {
                tmp.delete();
                JSObject r = new JSObject();
                r.put("ok", false);
                r.put("error", String.valueOf(e.getMessage()));
                call.resolve(r);
            } finally {
                if (con != null) con.disconnect();
                ADHAN_BUSY.set(false);
            }
        }).start();
    }

    private static final java.util.concurrent.atomic.AtomicBoolean ADHAN_BUSY = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final String[] ADHAN_HOSTS = { "mp3tourl.com", "ezjsfdphadbktnhtymbs.supabase.co", "raw.githubusercontent.com", "trpo20077-hash.github.io" };
    private static boolean adhanUrlAllowed(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        try {
            String h = Uri.parse(url).getHost();
            if (h == null) return false;
            h = h.toLowerCase(java.util.Locale.ROOT);
            for (String a : ADHAN_HOSTS) if (h.equals(a) || h.endsWith("." + a)) return true;
        } catch (Exception e) {}
        return false;
    }
    // MP3 (ID3 أو إطار MPEG) أو M4A/AAC أو OGG
    private static boolean looksLikeAudio(File f) {
        byte[] b = new byte[12];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { if (in.read(b) < 12) return false; } catch (Exception e) { return false; }
        if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') return true;
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) return true;
        if (b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return true;
        if (b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') return true;
        return false;
    }

    // ===================== الموثوقية =====================

    @PluginMethod
    public void status(PluginCall call) {
        Context c = getContext();
        JSObject r = new JSObject();
        r.put("notifications", NotificationManagerCompat.from(c).areNotificationsEnabled());
        r.put("exact", AdhanScheduler.canExact(c));
        boolean batt = true;
        if (Build.VERSION.SDK_INT >= 23) {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            batt = pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        }
        r.put("battery", batt);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        r.put("alarmVol", am != null ? am.getStreamVolume(AudioManager.STREAM_ALARM) : -1);
        r.put("alarmMax", am != null ? am.getStreamMaxVolume(AudioManager.STREAM_ALARM) : -1);
        File f = AdhanService.adhanFile(c);
        r.put("file", f.exists() && f.length() > 20000);
        r.put("maker", Build.MANUFACTURER);
        r.put("sdk", Build.VERSION.SDK_INT);
        r.put("next", AdhanScheduler.nextAt(c));
        r.put("count", AdhanScheduler.count(c));
        call.resolve(r);
    }

    private String pkg() { return getContext().getPackageName(); }

    private boolean open(Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private Intent appDetails() {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg()));
    }

    @PluginMethod
    public void openExactAlarm(PluginCall call) {
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 31) ok = open(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + pkg())));
        if (!ok) open(appDetails());
        call.resolve();
    }

    @PluginMethod
    public void requestBattery(PluginCall call) {
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 23) {
            // بدون صلاحية REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (مقيّدة في Google Play): نفتح قائمة إعدادات البطارية ليختار المستخدم «حرم» بنفسه
            ok = open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
        if (!ok) open(appDetails());
        call.resolve();
    }

    @PluginMethod
    public void openNotifications(PluginCall call) {
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 26) {
            ok = open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg()));
        }
        if (!ok) open(appDetails());
        call.resolve();
    }

    @PluginMethod
    public void openAppSettings(PluginCall call) {
        open(appDetails());
        call.resolve();
    }

    @PluginMethod
    public void openLocationSettings(PluginCall call) {
        if (!open(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))) open(appDetails());
        call.resolve();
    }

    @PluginMethod
    public void openAutostart(PluginCall call) {
        String[][] list = {
            { "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity" },
            { "com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity" },
            { "com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity" },
            { "com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity" },
            { "com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity" },
            { "com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity" },
            { "com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity" },
            { "com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity" },
            { "com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity" },
            { "com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity" },
            { "com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity" },
            { "com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity" },
            { "com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity" },
            { "com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity" }
        };
        PackageManager pm = getContext().getPackageManager();
        boolean opened = false;
        for (String[] it : list) {
            Intent i = new Intent();
            i.setComponent(new ComponentName(it[0], it[1]));
            if (i.resolveActivity(pm) != null && open(i)) { opened = true; break; }
        }
        if (!opened) open(appDetails());
        JSObject r = new JSObject();
        r.put("opened", opened);
        call.resolve(r);
    }

    // ===================== الموقع =====================

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(getContext(), Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(getContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @PluginMethod
    public void getLocation(PluginCall call) {
        if (!hasLocationPermission()) {
            requestPermissionForAlias("location", call, "locPermCallback");
            return;
        }
        readLocation(call);
    }

    @PermissionCallback
    private void locPermCallback(PluginCall call) {
        if (hasLocationPermission()) readLocation(call);
        else call.reject("تم رفض إذن الموقع", "DENIED");
    }

    private void resolveLoc(PluginCall call, Location l, boolean stale) {
        JSObject r = new JSObject();
        r.put("lat", l.getLatitude());
        r.put("lng", l.getLongitude());
        r.put("acc", l.hasAccuracy() ? l.getAccuracy() : 0);
        r.put("time", l.getTime());
        r.put("stale", stale);
        call.resolve(r);
    }

    @SuppressLint("MissingPermission")
    private void readLocation(final PluginCall call) {
        final LocationManager lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) { call.reject("no location service", "UNAVAILABLE"); return; }
        boolean gps = false, net = false;
        try { gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception e) {}
        try { net = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER); } catch (Exception e) {}
        if (!gps && !net) { call.reject("location is off", "OFF"); return; }

        Location best = null;
        try {
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (Exception e) {}
        long maxAge = call.getInt("maxAgeSec", 600) * 1000L;
        if (best != null && System.currentTimeMillis() - best.getTime() < maxAge) {
            resolveLoc(call, best, false);
            return;
        }

        final Location fallback = best;
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] done = { false };
        final LocationListener ll = new LocationListener() {
            @Override public void onLocationChanged(Location l) {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(this); } catch (Exception e) {}
                h.removeCallbacksAndMessages(null);
                resolveLoc(call, l, false);
            }
            @Override public void onStatusChanged(String p, int s, Bundle b) {}
            @Override public void onProviderEnabled(String p) {}
            @Override public void onProviderDisabled(String p) {}
        };
        final boolean useNet = net, useGps = gps;
        activeLm = lm; activeLl = ll;
        h.post(() -> {
            try { if (useNet) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 0, 0, ll, Looper.getMainLooper()); } catch (Exception e) {}
            try { if (useGps) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, ll, Looper.getMainLooper()); } catch (Exception e) {}
        });
        int timeout = Math.max(3000, Math.min(30000, call.getInt("timeout", 20000)));
        h.postDelayed(() -> {
            if (done[0]) return;
            done[0] = true;
            try { lm.removeUpdates(ll); } catch (Exception e) {}
            if (fallback != null) resolveLoc(call, fallback, true);
            else call.reject("timeout", "TIMEOUT");
        }, timeout);
    }

    // ===== تسجيل الدخول بحساب Google عبر نافذة أندرويد الأصلية (Credential Manager) =====
    // يرجع idToken فقط، ويتحقق منه Supabase في الخادم. لا تُحفظ أي كلمة سر داخل التطبيق.
    @PluginMethod
    public void googleSignIn(PluginCall call) {
        String clientId = call.getString("clientId", "");
        String nonce = call.getString("nonce", "");
        if (!GOOGLE_WEB_CLIENT_ID.equals(clientId)) { call.reject("bad client id", "BAD"); return; }
        if (getActivity() == null) { call.reject("no activity", "FAIL"); return; }
        GetSignInWithGoogleOption.Builder ob = new GetSignInWithGoogleOption.Builder(clientId);
        if (nonce != null && !nonce.isEmpty()) ob.setNonce(nonce);
        GetCredentialRequest req = new GetCredentialRequest.Builder().addCredentialOption(ob.build()).build();
        CredentialManager cm = CredentialManager.create(getContext());
        cm.getCredentialAsync(getActivity(), req, new CancellationSignal(), ContextCompat.getMainExecutor(getContext()),
            new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                @Override
                public void onResult(GetCredentialResponse res) {
                    Credential c = res.getCredential();
                    if (c instanceof CustomCredential && GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(c.getType())) {
                        try {
                            GoogleIdTokenCredential g = GoogleIdTokenCredential.createFrom(((CustomCredential) c).getData());
                            JSObject o = new JSObject();
                            o.put("idToken", g.getIdToken());
                            o.put("email", g.getId());
                            o.put("name", g.getDisplayName());
                            call.resolve(o);
                        } catch (Exception e) { call.reject("parse", "FAIL"); }
                    } else call.reject("unexpected credential", "FAIL");
                }
                @Override
                public void onError(GetCredentialException e) {
                    if (e instanceof GetCredentialCancellationException) call.reject("cancel", "CANCEL");
                    else if (e instanceof NoCredentialException) call.reject("no account", "NO_ACCOUNT");
                    else call.reject(String.valueOf(e.getMessage()), "FAIL");
                }
            });
    }

    @PluginMethod
    public void googleSignOut(PluginCall call) {
        try {
            CredentialManager cm = CredentialManager.create(getContext());
            cm.clearCredentialStateAsync(new ClearCredentialStateRequest(), new CancellationSignal(), ContextCompat.getMainExecutor(getContext()),
                new CredentialManagerCallback<Void, ClearCredentialException>() {
                    @Override public void onResult(Void r) { call.resolve(); }
                    @Override public void onError(ClearCredentialException e) { call.resolve(); }
                });
        } catch (Exception e) { call.resolve(); }
    }
}
