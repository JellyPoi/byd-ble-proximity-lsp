package com.byd.proxguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Debug-only control entry (BuildFlags.DEBUG builds only; release builds ignore everything).
 * adb shell am broadcast -a com.byd.proxguard.CTL --es cmd <enable|disable|status|pi|lock|rssi|auth|result|hello|session|armed|scan_on|scan_off|state|cdm|motion|left|appcmd|config> ...
 */
public class CtlReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!BuildFlags.DEBUG) return;
        if (intent == null) return;
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null) return;
        GuardLog.i("CTL(debug) cmd=" + cmd);
        try {
            GuardEngine g = GuardEngine.get(context);
            if ("enable".equals(cmd)) g.setEnabled(true);
            else if ("disable".equals(cmd)) g.setEnabled(false);
            else if ("status".equals(cmd)) g.debugDumpStatus();
            else if ("pi".equals(cmd)) g.debugInjectPi(intent.getIntExtra("rssi", -80));
            else if ("lock".equals(cmd)) g.debugInjectLock(intent.getIntExtra("lock", 1),
                    intent.getIntExtra("powerGear", -1), intent.getIntExtra("readyLight", -1),
                    intent.getIntExtra("carStatus", -1));
            else if ("fk".equals(cmd)) g.debugSetFk(intent.getIntExtra("value", 0));
            else if ("rssi".equals(cmd)) g.debugInjectRssi(intent.getIntExtra("rssi", -80));
            else if ("auth".equals(cmd)) g.debugInjectAuthOk();
            else if ("conn".equals(cmd)) g.debugInjectConn(intent.getIntExtra("state", 5),
                    intent.getIntExtra("errNo", -1), intent.getIntExtra("subErrNo", -1));
            else if ("connfail".equals(cmd)) g.debugInjectConnFail(intent.getIntExtra("code", 304));
            else if ("scanfail".equals(cmd)) g.debugInjectScanFail(intent.getIntExtra("code", 10));
            else if ("ready".equals(cmd)) g.debugInjectReady();
            else if ("chanready".equals(cmd)) g.debugInjectChanReady();
            else if ("connreq".equals(cmd)) g.debugInjectConnReq(intent.getStringExtra("src"));
            else if ("result".equals(cmd)) g.debugInjectCmdResult(intent.getIntExtra("id", 9001), intent.getIntExtra("result", 1),
                    intent.getStringExtra("failReason"), intent.getIntExtra("doorStates", -1));
            else if ("hello".equals(cmd)) g.debugInjectHello(intent.getStringExtra("mac"));
            else if ("session".equals(cmd)) g.debugSetSession(intent.getBooleanExtra("alive", true), intent.getBooleanExtra("success", false));
            else if ("armed".equals(cmd)) g.debugSetArmed(intent.getBooleanExtra("armed", true));
            else if ("scan_on".equals(cmd)) g.debugForceScan();
            else if ("scan_off".equals(cmd)) g.debugStopScan();
            else if ("state".equals(cmd)) g.debugSetState(intent.getIntExtra("state", 0));
            else if ("cdm".equals(cmd)) g.debugInjectCdm(!"disappeared".equals(intent.getStringExtra("ev")),
                    intent.getStringExtra("mac"));
            else if ("motion".equals(cmd)) g.debugInjectMotion(intent.getBooleanExtra("steps", false));
            else if ("appcmd".equals(cmd)) g.debugInjectAppCmd(intent.getIntExtra("id", 9001));
            else if ("manlock".equals(cmd)) g.manualLock();
            else if ("left".equals(cmd)) g.debugInjectLeft();
            else if ("config".equals(cmd)) g.applyConfig(intent.getIntExtra("u", -75), intent.getIntExtra("l", -85),
                    intent.getBooleanExtra("preheat", false), intent.getBooleanExtra("fgs", false), intent.getBooleanExtra("pin", true));
            else GuardLog.w("CTL(debug) unknown cmd=" + cmd);
        } catch (Throwable t) {
            GuardLog.e("CTL ex " + t);
        }
    }
}
