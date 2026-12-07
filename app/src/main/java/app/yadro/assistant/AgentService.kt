package app.yadro.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Фоновая служба: держит ассистента живым, когда приложение свёрнуто, и слушает Telegram-бота. */
class AgentService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Ядро на связи")
            .setContentText("Ждёт ваших задач")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1, n)
            }
        } catch (e: Exception) {
            Bus.log("Фоновая служба не запустилась: ${e.message}")
        }
        TelegramBot.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    companion object {
        private const val CH_SERVICE = "yadro_service"
        private const val CH_RESULT = "yadro_result"

        private fun channels(ctx: Context) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Работа в фоне", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_RESULT, "Результаты задач", NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun ensure(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, AgentService::class.java))
            } catch (e: Exception) {
                Bus.log("Не удалось запустить фоновую службу: ${e.message}")
            }
        }

        /** Уведомление с итогом, если экран ассистента сейчас не открыт. */
        fun notifyResult(text: String) {
            try {
                val ctx = App.ctx
                channels(ctx)
                val open = PendingIntent.getActivity(
                    ctx, 1, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val n = Notification.Builder(ctx, CH_RESULT)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Ядро")
                    .setContentText(text.take(120))
                    .setStyle(Notification.BigTextStyle().bigText(text.take(1500)))
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build()
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(2, n)
            } catch (e: Exception) {
            }
        }
    }
}

/** После перезагрузки телефона снова слушаем Telegram, если бот настроен. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            if (Store.str("tg_token").isNotBlank()) AgentService.ensure(context.applicationContext)
        } catch (e: Exception) {
        }
    }
}
