package com.conconc.metalud;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

public class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(confirm);
            }
        } else if (st == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(ctx, "Installed!", Toast.LENGTH_LONG).show();
            final String pkg=i.getStringExtra("pkg");final int id=i.getIntExtra("license_session",-1);
            if(id>=0&&pkg!=null){
                final PendingResult pending=goAsync();
                new Thread(() -> { try {LicenseStore.installed(ctx.getApplicationContext(),id,pkg);} finally {pending.finish();} },"MetaludActivation").start();
            }
        } else {
            LicenseStore.failed(ctx,i.getIntExtra("license_session",-1));
            Toast.makeText(ctx, "Install failed: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show();
        }
    }
}
