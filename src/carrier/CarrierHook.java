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
 * Debug via System.out (-> logcat tag "System.out", no android.jar needed).
 */
public final class CarrierHook implements InvocationHandler {

    // Hardcoded T-Mobile US for the test branch.
    static final String NAME = "T-Mobile";
    static final String MCC  = "310";
    static final String MNC  = "260";
    static final String ISO  = "us";
    static final int    CID  = 1;

    private static void log(String s) { System.out.println("COPGCarrier: " + s); }

    private final Object real;   // real ISub binder proxy
    private CarrierHook(Object real) { this.real = real; }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Object result;
        try {
            result = method.invoke(real, args);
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
            try {
                Field ce = tm.getDeclaredField("sServiceHandleCacheEnabled");
                ce.setAccessible(true);
                ce.setBoolean(null, true);
            } catch (Throwable t) { log("cacheEnable err: " + t); }

            Method g = tm.getDeclaredMethod("getSubscriptionService");
            g.setAccessible(true);
            Object real = g.invoke(null);
            log("real ISub = " + real);
            if (real == null) { log("no ISub"); return; }

            Field f = tm.getDeclaredField("sISub");
            f.setAccessible(true);
            Object cur = f.get(null);
            if (cur != null && Proxy.isProxyClass(cur.getClass())) { log("already proxy"); return; }

            Class<?> isub = Class.forName("com.android.internal.telephony.ISub");
            Object proxy = Proxy.newProxyInstance(
                    CarrierHook.class.getClassLoader(),
                    new Class<?>[]{ isub },
                    new CarrierHook(real));
            f.set(null, proxy);
            log("sISub swapped -> proxy OK");
        } catch (Throwable t) {
            log("install err: " + t);
        }
    }
}
