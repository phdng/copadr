package copg.carrier;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Reference (non-stealth) carrier spoof for the SubscriptionInfo/binder path.
 * Swaps TelephonyManager.sISub with a Proxy that rebuilds every returned
 * SubscriptionInfo via its Builder with fake carrier fields. All reflection,
 * so it compiles with no android.jar. Loaded via InMemoryDexClassLoader from
 * the native module, then the .so unloads (the dex + proxy stay resident).
 */
public final class CarrierHook implements InvocationHandler {

    // Hardcoded T-Mobile US for the test branch.
    static final String NAME = "T-Mobile";
    static final String MCC  = "310";
    static final String MNC  = "260";
    static final String ISO  = "us";
    static final int    CID  = 1;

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
            return rewrite(result);
        } catch (Throwable t) {
            return result;
        }
    }

    @SuppressWarnings("unchecked")
    private static Object rewrite(Object o) throws Exception {
        if (o == null) return null;
        if (o instanceof List) {
            List<Object> in = (List<Object>) o;
            List<Object> out = new ArrayList<Object>(in.size());
            for (Object e : in) out.add(fake(e));
            return out;
        }
        return fake(o);
    }

    private static Object fake(Object o) {
        try {
            if (o == null || !"android.telephony.SubscriptionInfo".equals(o.getClass().getName()))
                return o;
            Class<?> si = o.getClass();
            Class<?> b = Class.forName("android.telephony.SubscriptionInfo$Builder");
            Object bld = b.getConstructor(si).newInstance(o);
            call(b, bld, "setCarrierName", CharSequence.class, NAME);
            call(b, bld, "setDisplayName", CharSequence.class, NAME);
            call(b, bld, "setMcc", String.class, MCC);
            call(b, bld, "setMnc", String.class, MNC);
            call(b, bld, "setCountryIso", String.class, ISO);
            callInt(b, bld, "setCarrierId", CID);
            return b.getMethod("build").invoke(bld);
        } catch (Throwable t) {
            return o;
        }
    }

    private static void call(Class<?> b, Object bld, String m, Class<?> t, Object v) {
        try { b.getMethod(m, t).invoke(bld, v); } catch (Throwable ignored) {}
    }
    private static void callInt(Class<?> b, Object bld, String m, int v) {
        try { b.getMethod(m, int.class).invoke(bld, Integer.valueOf(v)); } catch (Throwable ignored) {}
    }

    /** Entry point called from native (JNI). */
    public static void install() {
        try {
            Class<?> tm = Class.forName("android.telephony.TelephonyManager");
            Field ce = tm.getDeclaredField("sServiceHandleCacheEnabled");
            ce.setAccessible(true);
            ce.setBoolean(null, true);
            Method g = tm.getDeclaredMethod("getSubscriptionService");
            g.setAccessible(true);
            Object real = g.invoke(null);
            if (real == null) return;
            Field f = tm.getDeclaredField("sISub");
            f.setAccessible(true);
            Object cur = f.get(null);
            if (cur != null && Proxy.isProxyClass(cur.getClass())) return;  // already hooked
            Class<?> isub = Class.forName("com.android.internal.telephony.ISub");
            Object proxy = Proxy.newProxyInstance(
                    CarrierHook.class.getClassLoader(),
                    new Class<?>[]{ isub },
                    new CarrierHook(real));
            f.set(null, proxy);
        } catch (Throwable ignored) {}
    }
}
