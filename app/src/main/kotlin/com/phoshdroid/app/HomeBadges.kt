package com.phoshdroid.app

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow

/** Opt-in Android binding. Keep package identities in memory only, never notification contents. */
class HomeBadges : NotificationListenerService() {
    override fun onListenerConnected() = update()
    override fun onNotificationPosted(sbn: StatusBarNotification) = update()
    override fun onNotificationRemoved(sbn: StatusBarNotification) = update()
    override fun onNotificationRankingUpdate(rankingMap: RankingMap) = update()

    private fun update() {
        packages.value = runCatching {
            val ranking = Ranking()
            val map = currentRanking
            val users = getSystemService(android.os.UserManager::class.java)
            activeNotifications.orEmpty().filter {
                !it.isOngoing && map.getRanking(it.key, ranking) && ranking.canShowBadge()
            }.map { "${users.getSerialNumberForUser(it.user)}/${it.packageName}" }.toSet()
        }.getOrDefault(emptySet())
    }

    override fun onListenerDisconnected() { packages.value = emptySet() }
    override fun onDestroy() {
        packages.value = emptySet()
        super.onDestroy()
    }

    internal companion object {
        val packages = MutableStateFlow<Set<String>>(emptySet())
    }
}
