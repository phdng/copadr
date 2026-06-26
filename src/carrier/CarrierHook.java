/*
 * Copyright 2026 Alireza Parsi — COPG
 * https://github.com/AlirezaParsi/COPG
 * SPDX-License-Identifier: Apache-2.0
 *
 * Original work. If you reuse this carrier-spoof technique, retain this notice
 * and credit the COPG project (Apache-2.0 §4).
 */
package copg.carrier;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * Reference (non-stealth) carrier spoof for the SubscriptionInfo/binder path.
 * Swaps TelephonyManager.sISub with a Proxy that mutates every returned
 * SubscriptionInfo's carrier fields in place. All reflection (compiles with no
 * android.jar). Loaded via InMemoryDexClassLoader from the native module AFTER
 * hidden-API exemption; the .so then unloads (dex + proxy stay resident).
 *
 * TIMING: install() runs in Zygote specializeAppProcess — BEFORE the app's
 * RuntimeInit, so TelephonyFrameworkInitializer.getTelephonyServiceManager() is
 * still null and resolving the real ISub here NPEs. We therefore install the
 * proxy with real=null and resolve the real ISub LAZILY on the first invoke()
 * (which always fires from an app thread, post-init, when the initializer is up).
 */
public final class CarrierHook implements InvocationHandler {

    // Hardcoded T-Mobile US for the test branch.
    static final String NAME = "T-Mobile";
    static final String MCC  = "310";
    static final String MNC  = "260";
    static final String ISO  = "us";
    static final int    CID  = 1;

    // android.util.Log works at specialize time (writes the log socket directly);
    // the app's System.out is NOT yet redirected to logcat this early, so reflect Log.i.
    private static Method sLogI;
    static {
        try {
            Class<?> L = Class.forName("android.util.Log");
            sLogI = L.getMethod("i", String.class, String.class);
        } catch (Throwable ignored) {}
    }
    private static void log(String s) {
        try {
            if (sLogI != null) { sLogI.invoke(null, "COPGCarrier", s); return; }
        } catch (Throwable ignored) {}
        System.out.println("COPGCarrier: " + s);
    }

    private volatile Object real;   // real ISub binder, resolved lazily on first call
    private CarrierHook() {}

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Object r = real;
        if (r == null) {
            r = resolveReal();
            real = r;
            log("lazy real ISub = " + r);
        }
        if (r == null) {
            // Nothing to delegate to; let the app see a null-ish result rather than crash.
            log("no real ISub for " + method.getName());
            Class<?> rt = method.getReturnType();
            if (rt == int.class || rt == short.class || rt == byte.class) return 0;
            if (rt == long.class) return 0L;
            if (rt == boolean.class) return false;
            return null;
        }
        Object result;
        try {
            result = method.invoke(r, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
        try {
            rewrite(result, method.getName());
        } catch (Throwable t) {
            log("invoke " + method.getName() + " err: " + t);
        }
        return result;
    }

    /**
     * Resolve the real ISub binder WITHOUT TelephonyManager.getSubscriptionService()
     * (which returns our own proxy now, and whose initializer is null at specialize).
     * Goes straight through TelephonyFrameworkInitializer -> ServiceRegisterer.get().
     */
    private static Object resolveReal() {
        try {
            Class<?> tfi = Class.forName("android.telephony.TelephonyFrameworkInitializer");
            Method gtsm = tfi.getMethod("getTelephonyServiceManager");
            gtsm.setAccessible(true);
            Object tsm = gtsm.invoke(null);
            if (tsm == null) { log("TelephonyServiceManager null"); return null; }
            Method greg = tsm.getClass().getMethod("getSubscriptionServiceRegisterer");
            greg.setAccessible(true);
            Object reg = greg.invoke(tsm);
            if (reg == null) { log("Registerer null"); return null; }
            Method get = reg.getClass().getMethod("get");
            get.setAccessible(true);
            Object binder = get.invoke(reg);   // IBinder
            if (binder == null) { log("isub binder null"); return null; }
            Class<?> ibinder = Class.forName("android.os.IBinder");
            Class<?> stub = Class.forName("com.android.internal.telephony.ISub$Stub");
            Method asI = stub.getMethod("asInterface", ibinder);
            return asI.invoke(null, binder);
        } catch (Throwable t) {
            log("resolveReal err: " + t);
            return null;
        }
    }

    private static void rewrite(Object o, String from) {
        if (o == null) return;
        if (o instanceof List) {
            for (Object e : (List<?>) o) fake(e, from);
        } else {
            fake(o, from);
        }
    }

    private static void fake(Object o, String from) {
        if (o == null || !"android.telephony.SubscriptionInfo".equals(o.getClass().getName())) return;
        log("faking SubscriptionInfo from " + from);
        setObj(o, "mCarrierName", NAME);
        setObj(o, "mDisplayName", NAME);
        setObj(o, "mMcc", MCC);
        setObj(o, "mMnc", MNC);
        setObj(o, "mCountryIso", ISO);
        setInt(o, "mCarrierId", CID);
    }

    private static void setObj(Object o, String name, Object v) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, v);
        } catch (Throwable t) { log("setObj " + name + " err: " + t); }
    }
    private static void setInt(Object o, String name, int v) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.setInt(o, v);
        } catch (Throwable t) { log("setInt " + name + " err: " + t); }
    }

    /** Entry point called from native (JNI) after hidden-API exemption. */
    public static void install() {
        try {
            log("install start");
            Class<?> tm = Class.forName("android.telephony.TelephonyManager");
            // Force the cached path so getSubscriptionService() returns sISub (our proxy).
            try {
                Field ce = tm.getDeclaredField("sServiceHandleCacheEnabled");
                ce.setAccessible(true);
                ce.setBoolean(null, true);
            } catch (Throwable t) { log("cacheEnable err: " + t); }

            Field f = tm.getDeclaredField("sISub");
            f.setAccessible(true);
            Object cur = f.get(null);
            if (cur != null && Proxy.isProxyClass(cur.getClass())) { log("already proxy"); return; }

            Class<?> isub = Class.forName("com.android.internal.telephony.ISub");
            Object proxy = Proxy.newProxyInstance(
                    CarrierHook.class.getClassLoader(),
                    new Class<?>[]{ isub },
                    new CarrierHook());   // real resolved lazily on first call
            f.set(null, proxy);
            log("sISub swapped -> lazy proxy OK");
        } catch (Throwable t) {
            Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t;
            log("install err: " + t + " | cause: " + c);
            StackTraceElement[] st = c.getStackTrace();
            for (int i = 0; i < st.length && i < 6; i++) log("  at " + st[i]);
        }
    }
}
