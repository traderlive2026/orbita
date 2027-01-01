package br.com.orbita.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Enquanto uma cópia está aberta, espera a pessoa sair dela (tela inicial ou tela apagada) e esconde as cópias de novo.
 * Quando o espaço está pausado, o Android tira os ícones da lista de apps.
 */
class Guarda : Service() {
    companion object {
        private var opened = -60_000L
        /** A cópia acabou de ser chamada: a saída do Órbita é por causa dela. */
        fun opening() = SystemClock.elapsedRealtime() - opened < 6_000
        fun watch(c: Context, open: Boolean) {
            if (!Copias.hides(c)) return
            if (open) opened = SystemClock.elapsedRealtime()
            runCatching { c.startForegroundService(Intent(c, Guarda::class.java)) }.onFailure { android.util.Log.w("Orbita", "guarda", it) }
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private val ear = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (i.action == Intent.ACTION_SCREEN_OFF || i.getStringExtra("reason") == "homekey") leave() }
    }

    override fun onBind(i: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("guarda", "Órbita aberto", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val n = Notification.Builder(this, "guarda").setSmallIcon(R.drawable.o_check).setContentTitle("Órbita").setVisibility(Notification.VISIBILITY_SECRET).build()
        runCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(8, n) }.onFailure { android.util.Log.w("Orbita", "guarda", it); stopSelf() }
        @Suppress("DEPRECATION") val f = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(ear, f, RECEIVER_NOT_EXPORTED) else registerReceiver(ear, f)
    }
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int { main.removeCallbacksAndMessages(null); seen = System.currentTimeMillis(); since = 0; main.postDelayed(look, 4_000); return START_NOT_STICKY }
    override fun onDestroy() { super.onDestroy(); main.removeCallbacksAndMessages(null); runCatching { unregisterReceiver(ear) } }

    /** Quem usa gestos sai sem o Android avisar: confere se a tela inicial voltou e ficou. Passar pelos recentes não conta. */
    private val look = object : Runnable { override fun run() { if (atHome()) leave() else main.postDelayed(this, 1_500) } }
    private val home by lazy { packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }
    private var seen = System.currentTimeMillis(); private var since = 0L
    private fun atHome(): Boolean = runCatching {
        val now = System.currentTimeMillis(); val l = getSystemService(UsageStatsManager::class.java).queryEvents(seen, now); val e = UsageEvents.Event()
        while (l.hasNextEvent()) { l.getNextEvent(e); seen = maxOf(seen, e.timeStamp + 1)
            if (e.packageName == home) { if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) since = e.timeStamp else if (e.eventType == UsageEvents.Event.ACTIVITY_PAUSED) since = 0 } }
        since > 0 && now - since > 2_500
    }.getOrDefault(false)

    /** No meio de uma ligação não esconde: derrubaria a chamada. Espera acabar. */
    private fun leave() {
        main.removeCallbacksAndMessages(null)
        if (!Copias.hides(this)) return stopSelf()   // a pessoa desligou a chave
        if (getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) { main.postDelayed({ leave() }, 5_000); return }
        Copias.pause(this, true) { stopSelf() }
    }
}
