package br.com.orbita.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.os.storage.StorageManager
import java.io.File

/**
 * Abre o Órbita quando um pendrive ou cartão é conectado. Vem desligado; o Android só o acorda nesse momento.
 * Abrir uma tela a partir daqui exige a permissão "Sobrepor a outros apps".
 */
class Conectado : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MEDIA_MOUNTED) return
        // O cartão que já estava dentro é "montado" de novo quando o aparelho liga: isso não conta.
        if (SystemClock.elapsedRealtime() < 150_000) return
        val path = i.data?.path ?: return
        val volume = c.getSystemService(StorageManager::class.java).getStorageVolume(File(path)) ?: return
        if (!volume.isRemovable) return
        runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("volume", path)) }
    }
}
