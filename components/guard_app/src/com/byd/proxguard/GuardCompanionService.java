package com.byd.proxguard;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceService;

/**
 * v0.12 (E7 / HyperOS experiment A): CompanionDeviceService.
 * The system's CompanionDeviceManager owns device presence; onDeviceAppeared is delivered even while
 * HyperOS MiuiScanManager suspends third-party BLE scans on screen-off (verified v0.15, docs/15 §5.22).
 * v0.16: forward the presence events into GuardEngine (trigger only; unlock/leave stay LINK-driven).
 * Must be declared with permission android.permission.BIND_COMPANION_DEVICE_SERVICE and the
 * android.companion.CompanionDeviceService intent-filter (see AndroidManifest.xml).
 */
public class GuardCompanionService extends CompanionDeviceService {
    @Override
    public void onDeviceAppeared(AssociationInfo associationInfo) {
        report("onDeviceAppeared", associationInfo);
    }

    @Override
    public void onDeviceDisappeared(AssociationInfo associationInfo) {
        report("onDeviceDisappeared", associationInfo);
    }


    private void report(String ev, AssociationInfo info) {
        GuardEngine eng = null;
        try {
            eng = GuardEngine.get(getApplicationContext());
        } catch (Throwable t) {
        }
        String mac = null;
        String s;
        try {
            mac = info == null ? null : String.valueOf(info.getDeviceMacAddress());
            s = info == null ? "null" : ("mac=" + mac + " id=" + info.getId());
        } catch (Throwable t) {
            s = String.valueOf(info);
        }
        GuardLog.i("CDM " + ev + " " + s);
        if (eng != null) {
            try {
                eng.onCdmEvent("onDeviceAppeared".equals(ev), mac);
            } catch (Throwable t) {
                GuardLog.w("CDM engine notify failed: " + t);
            }
        }
    }
}
