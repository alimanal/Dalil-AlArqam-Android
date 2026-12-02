package com.example.caller

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.db.model.CallerLookupResult

object CallerNotificationHelper {

    private const val CHANNEL_ID = "daleel_caller_id_channel"
    private const val NOTIFICATION_ID = 1044

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.caller_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.caller_channel_desc)
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    fun showCallerNotification(
        context: Context,
        result: CallerLookupResult,
        isOutgoing: Boolean,
        showOnLockScreen: Boolean
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java)

        val directionLabel = if (isOutgoing) "مكالمة صادرة" else "مكالمة واردة"
        val simText = result.simLabel?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        val title = result.primaryName ?: context.getString(R.string.caller_not_found)
        val othersCount = (result.namesByFrequency.size - 1).coerceAtLeast(0)
        val compactSubtitle = buildString {
            append(result.queriedRawNumber)
            append(" ($directionLabel$simText)")
            if (othersCount > 0) append(" • +$othersCount أسماء أخرى")
        }

        val expandedText = if (result.namesByFrequency.isEmpty()) {
            "$directionLabel$simText\nالرقم: ${result.queriedRawNumber}\n${context.getString(R.string.caller_not_found)}"
        } else {
            buildString {
                append("$directionLabel$simText • ${result.queriedRawNumber}\n")
                append("جميع الأسماء المرتبطة (${result.namesByFrequency.size}):\n")
                result.namesByFrequency.forEachIndexed { idx, nf ->
                    append("${idx + 1}. ${nf.rawName} (${nf.occurrenceCount}×)\n")
                }
            }.trim()
        }

        val openIntent = if (showOnLockScreen) {
            Intent(context, CallerLockScreenActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(CallerLockScreenActivity.EXTRA_PHONE, result.queriedRawNumber)
                putExtra(CallerLockScreenActivity.EXTRA_DIRECTION, directionLabel)
                putExtra(CallerLockScreenActivity.EXTRA_SIM, result.simLabel)
            }
        } else {
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("lookup_phone", result.queriedRawNumber)
            }
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(compactSubtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(
                if (showOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC
                else NotificationCompat.VISIBILITY_PRIVATE
            )
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        nm.notify(NOTIFICATION_ID, builder.build())
    }

    fun dismissNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancel(NOTIFICATION_ID)
    }
}
