# CarrierHook (simcard test branch)

Reference, **resident (non-stealth)** spoof for the `SubscriptionInfo`/binder carrier
path — what `SubscriptionManager.getActiveSubscriptionInfoList()` returns (used by
DevInfo/DevCheck per-SIM screens). The legacy `TelephonyManager.get*Operator*` getters
are prop-backed and handled by the COW forge instead (zero-residency).

`getActiveSubscriptionInfoList()` is a direct ISub binder call with **no in-process
cache** (verified on Android 16), so there is no plant-and-unload forge. This hook swaps
`TelephonyManager.sISub` with a `java.lang.reflect.Proxy` that rebuilds every returned
`SubscriptionInfo` (via its `Builder`) with fake carrier fields. The dex + proxy stay
resident; only the `.so` unloads. **Detectable — use only where detection is irrelevant,
never anti-cheat games.**

## Regenerate the embedded dex (`../carrier_dex.h`)
```
javac --release 8 -d out CarrierHook.java
d8 --min-api 26 --output . out/copg/carrier/*.class      # -> classes.dex
{ echo '#pragma once'
  echo 'static const unsigned char CARRIER_DEX[] = {'
  od -An -v -tx1 classes.dex | awk '{for(i=1;i<=NF;i++)printf "0x%s,",$i; print ""}'
  echo '};'
  echo 'static const unsigned int CARRIER_DEX_LEN = sizeof(CARRIER_DEX);'
} > ../carrier_dex.h
```
