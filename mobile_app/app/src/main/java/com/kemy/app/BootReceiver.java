package com.kemy.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Estação de casa volta sozinha depois que o aparelho reinicia (queda de luz etc.). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (Casa.cofre(ctx).getBoolean("avisos", false)) {   // avisos do PC também voltam sozinhos
            Intent av = new Intent(ctx, AvisosService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(av); else ctx.startService(av);
        }
        if (!Casa.cofre(ctx).getBoolean("estacao", false)) return;
        Intent s = new Intent(ctx, EstacaoService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(s);
        else ctx.startService(s);
    }
}
