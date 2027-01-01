package com.updateanything.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class UpdateWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    companion object {
        fun refreshAll(context: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(context, UpdateWidgetProvider::class.java))
                for (id in ids) {
                    updateWidget(context, mgr, id)
                }
            }
        }

        private fun updateWidget(context: Context, mgr: AppWidgetManager, id: Int) {
            val apps = AppStore.load(context)
            val pending = apps.count { app ->
                val inst = ApkUpdater.getInstalledVersion(context, app)
                app.updateAvailable && inst != null && app.ignoredModTag != app.lastRemoteModTag
            }
            val views = RemoteViews(context.packageName, R.layout.widget_update_anything)
            views.setTextViewText(
                R.id.tvWidgetStatus,
                when (pending) {
                    0 -> "All apps up to date"
                    1 -> "1 update ready"
                    else -> "$pending updates ready"
                }
            )
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                99,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, pi)
            mgr.updateAppWidget(id, views)
        }
    }
}

