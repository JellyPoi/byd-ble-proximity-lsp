package com.byd.proxguard;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceService;

/**
 * v0.12 (E7 / HyperOS experiment A): CompanionDeviceService.
 * The system's CompanionDeviceManager owns device presence; onDeviceAppeared should be delivered
 * even while HyperOS MiuiScanManager suspends third-party BLE scans on screen-off. We only log it.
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
        try {
            GuardEngine.get(getApplicationContext());
        } catch (Throwable t) {
        }
        String s;
        try {
            s = info == null ? "null" : ("mac=" + info.getDeviceMacAddress() + " id=" + info.getId());
        } catch (Throwable t) {
            s = String.valueOf(info);
        }
        GuardLog.i("CDM " + ev + " " + s);
    }
}
