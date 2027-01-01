package me.rerere.rikkahub.enhancement.automation

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.rerere.rikkahub.AppScope
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

class AutomationBootReceiver : BroadcastReceiver(), KoinComponent {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Unit
            else -> return
        }

        val pending = goAsync()
        get<AppScope>().launch(Dispatchers.IO) {
            try {
                get<AutomationScheduler>().rescheduleAll()
            } catch (e: Exception) {
                Log.w("AutomationBootReceiver", "Unable to reschedule automation", e)
            } finally {
                pending.finish()
            }
        }
    }
}
