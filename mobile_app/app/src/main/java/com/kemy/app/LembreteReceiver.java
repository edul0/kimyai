package com.kemy.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;

/** Dispara a notificação do lembrete (funciona com o app fechado). */
public class LembreteReceiver extends BroadcastReceiver {
    static final String CANAL = "kemy_lembretes";

    static void criarCanal(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CANAL, "Lembretes da Kemy", NotificationManager.IMPORTANCE_HIGH);
            c.setDescription("Avisos que você pediu pra Kemy");
            ctx.getSystemService(NotificationManager.class).createNotificationChannel(c);
        }
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        criarCanal(ctx);
        String texto = intent.getStringExtra("texto");
        int id = intent.getIntExtra("id", 1);
        Intent abrir = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, id, abrir, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder n = new NotificationCompat.Builder(ctx, CANAL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Kemy")
                .setContentText(texto == null ? "Lembrete" : texto)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(texto == null ? "Lembrete" : texto))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi);
        try {
            ctx.getSystemService(NotificationManager.class).notify(id, n.build());
        } catch (SecurityException ignored) {}   // sem permissão de notificação
    }
}
