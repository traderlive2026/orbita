package br.com.orbita.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import java.io.File

/**
 * Apps duplicados. A cópia fica no perfil de trabalho do Android, que é oficial e separa conta, arquivos e avisos.
 * O Órbita existe dos dois lados: deste mostra o menu, do outro instala e apaga.
 */
object Copias {
    const val ACTION = "br.com.orbita.app.COPIAR"
    enum class Estado { PRONTO, PAUSADO, CRIAR, NAO_DA }

    private fun dpm(c: Context) = c.getSystemService(DevicePolicyManager::class.java)
    private fun users(c: Context) = c.getSystemService(UserManager::class.java)
    fun dono(c: Context) = ComponentName(c, "br.com.orbita.app.Dono")

    /** O caminho até o outro lado só existe se o perfil foi criado pelo Órbita. */
    @Suppress("DEPRECATION")
    private fun door(c: Context) = c.packageManager.queryIntentActivities(Intent(ACTION), 0).map { it.activityInfo }.firstOrNull { it.packageName != c.packageName }

    fun profile(c: Context): UserHandle? {
        if (door(c) == null) return null
        val l = runCatching { users(c).userProfiles.filter { it != Process.myUserHandle() } }.getOrDefault(emptyList())
        val kept = c.getSharedPreferences("orbita", 0).getLong("perfil", -1)
        // Há celulares com outros perfis (espaço privado, segundo espaço): vale o que o próprio Órbita anotou.
        return l.firstOrNull { users(c).getSerialNumberForUser(it) == kept } ?: l.singleOrNull()
    }
    fun remember(c: Context, u: UserHandle) = c.getSharedPreferences("orbita", 0).edit().putLong("perfil", users(c).getSerialNumberForUser(u)).apply()

    fun state(c: Context): Estado = when {
        BuildConfig.TV -> Estado.NAO_DA
        door(c) != null -> if (profile(c)?.let { runCatching { users(c).isQuietModeEnabled(it) || !users(c).isUserUnlocked(it) }.getOrDefault(false) } == true) Estado.PAUSADO else Estado.PRONTO
        runCatching { dpm(c).isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE) }.getOrDefault(false) -> Estado.CRIAR
        else -> Estado.NAO_DA
    }

    // ---- esconder: espaço pausado não mostra ícone nenhum ----
    private const val QUIET = "android.permission.MODIFY_QUIET_MODE"
    /** O Android só dá esta permissão pelo computador, uma vez. */
    fun mayHide(c: Context) = !BuildConfig.TV && c.checkSelfPermission(QUIET) == PackageManager.PERMISSION_GRANTED
    fun hides(c: Context) = mayHide(c) && c.getSharedPreferences("orbita", 0).getBoolean("esconder", true)
    private val line = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Pausa ou liga as cópias, uma ordem por vez. [then] recebe falso se o Android pediu a senha do celular ou recusou. */
    fun pause(c: Context, on: Boolean, then: (Boolean) -> Unit = {}) {
        val app = c.applicationContext
        line.execute {
            val ok = runCatching { val u = profile(app); u != null && (users(app).isQuietModeEnabled(u) == on || users(app).requestQuietModeEnabled(on, u)) }
                .onFailure { android.util.Log.w("Orbita", "pausar cópias", it) }.getOrDefault(false)
            android.os.Handler(android.os.Looper.getMainLooper()).post { then(ok) }
        }
    }

    // ---- deste lado: o que o outro lado contou por último ----
    class Uma(val pkg: String, val name: String, val notify: Boolean)
    private fun kept(c: Context) = c.getSharedPreferences("copias", 0)
    fun known(c: Context) = kept(c).getInt("versao", 0) == BuildConfig.VERSION_CODE
    fun forget(c: Context) = kept(c).edit().clear().commit()
    /** Cada resposta do outro lado traz a lista inteira. */
    fun learn(c: Context, i: Intent) { val l = i.getStringArrayExtra("copias") ?: return; val e = kept(c).edit().clear().putInt("versao", BuildConfig.VERSION_CODE).putStringSet("copias", l.toSet()).putStringSet("avisam", i.getStringArrayExtra("avisam").orEmpty().toSet())
        for (p in l) (label(c, p) ?: kept(c).getString("nome $p", null))?.let { e.putString("nome $p", it) }; e.commit() }
    @Suppress("DEPRECATION")
    private fun info(c: Context, p: String) = runCatching { c.packageManager.getApplicationInfo(p, PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrNull()
    private fun label(c: Context, p: String) = info(c, p)?.loadLabel(c.packageManager)?.toString()
    fun list(c: Context): List<Uma> { val k = kept(c); val on = k.getStringSet("avisam", null).orEmpty()
        val who = profile(c); val apps = c.getSystemService(android.content.pm.LauncherApps::class.java)
        return k.getStringSet("copias", null).orEmpty().filter { p -> who == null || runCatching { apps.isPackageEnabled(p, who) }.getOrDefault(true) }.map { Uma(it, k.getString("nome $it", null) ?: label(c, it) ?: it, it in on) }.sortedBy { plain(it.name) } }
    fun icon(c: Context, p: String): android.graphics.drawable.Drawable? { val d = info(c, p)?.loadIcon(c.packageManager) ?: c.packageManager.defaultActivityIcon; return profile(c)?.let { c.packageManager.getUserBadgedIcon(d, it) } ?: d }

    @Suppress("DEPRECATION")
    fun create(a: Activity, code: Int) = runCatching {
        a.startActivityForResult(Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, dono(a))
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true), code)
    }.isSuccess

    /** Manda o pedido para o Órbita do outro lado. */
    fun order(a: Activity, what: String, code: Int, app: ApplicationInfo? = null, pkg: String? = app?.packageName, notify: Boolean = false): Boolean {
        val to = door(a) ?: return false
        return runCatching { a.startActivityForResult(Intent(ACTION).setComponent(ComponentName(to.packageName, to.name)).putExtra("o que", what).putExtra("pacote", pkg)
            .putExtra("avisar", notify).putExtra("sistema", app != null && app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
            .putExtra("partes", app?.let { arrayOf(it.sourceDir) + it.splitSourceDirs.orEmpty() }), code) }.isSuccess
    }

    /** Do outro lado, logo depois de criado: liga a porta e esconde ali o resto do Órbita, para ninguém guardar arquivo no lugar errado. */
    fun prepare(c: Context) {
        val d = dpm(c); val me = dono(c)
        if (!d.isProfileOwnerApp(c.packageName)) return
        runCatching { d.setProfileName(me, "Apps duplicados") }
        // O nome engana: esta é a que deixa um pedido feito fora do perfil ser atendido dentro dele.
        d.addCrossProfileIntentFilter(me, IntentFilter(ACTION).apply { addCategory(Intent.CATEGORY_DEFAULT) }, DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT)
        for (r in listOf(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_UNINSTALL_APPS)) runCatching { d.clearUserRestriction(me, r) }
        fun set(n: String, on: Boolean) = runCatching { c.packageManager.setComponentEnabledSetting(ComponentName(c, "br.com.orbita.app.$n"),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP) }
        // Nada de lá aparece do lado de cá: nem no compartilhar, nem no copiar e colar, nem nos contatos, nem em miniaturas.
        for (r in listOf(UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE, "no_sharing_into_profile")) runCatching { d.addUserRestriction(me, r) }
        @Suppress("DEPRECATION") runCatching { d.setCrossProfileContactsSearchDisabled(me, true); d.setCrossProfileCallerIdDisabled(me, true); d.setBluetoothContactSharingDisabled(me, true) }
        runCatching { d.setScreenCaptureDisabled(me, true) }
        set("Copia", true); for (n in listOf("MainActivity", "Pendrive", "Receber", "Abrir", "Nuvem", "DriveActivity", "Conectado")) set(n, false)
        val p = inside(c); val mine = p.getStringSet("copias", null).orEmpty().toMutableSet()
        for (a in c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.applicationInfo }.distinctBy { it.packageName })
            if (a.packageName == c.packageName || a.packageName == "com.android.settings" || a.packageName in mine) continue
            else if (a.flags and ApplicationInfo.FLAG_SYSTEM == 0) mine += a.packageName   // cópias feitas na versão anterior
        p.edit().putStringSet("copias", mine).commit()
        for (a in mine) quiet(c, a, a in p.getStringSet("avisam", null).orEmpty())
        d.setProfileEnabled(me)
        p.edit().putInt("versao", BuildConfig.VERSION_CODE).commit()   // por último: se a energia acabar no meio, arruma de novo
    }

    // ---- do outro lado: guardar e mostrar ----
    fun inside(c: Context) = c.getSharedPreferences("dentro", 0)
    fun set(c: Context, k: String) = inside(c).getStringSet(k, null).orEmpty()
    // NUNCA usar setApplicationHidden nem setPackagesSuspended: o Android 16 reaplica isso ao ligar e, se faltou energia logo depois
    // da mudança, o sistema cai em "Cannot broadcast before boot completed" e o celular não liga mais. Visto no emulador em 31/12/2026.
    /** Avisos: proibidos enquanto a pessoa não ligar. Falso quando o Android não deixa o Órbita mandar nisso. */
    fun quiet(c: Context, p: String, notify: Boolean) = Build.VERSION.SDK_INT >= 33 && runCatching { dpm(c).setPermissionGrantState(dono(c), p, android.Manifest.permission.POST_NOTIFICATIONS, if (notify) DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED else DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED) }.getOrDefault(false)
}

class Dono : DeviceAdminReceiver() {
    override fun onProfileProvisioningComplete(c: Context, i: Intent) = Copias.prepare(c)
}

/** Respostas que o Android pede enquanto cria o perfil. */
class Perfil : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent.action == "android.app.action.GET_PROVISIONING_MODE") setResult(RESULT_OK, Intent().putExtra("android.app.extra.PROVISIONING_MODE", 2 /* perfil de trabalho */))
        else { runCatching { Copias.prepare(this) }; setResult(RESULT_OK) }
        finish()
    }
}

/** Do outro lado: instala, apaga uma cópia ou apaga todas. Sempre com a confirmação do Android ou desta tela. */
class Copia : Activity() {
    private val dpm by lazy { getSystemService(DevicePolicyManager::class.java) }
    private val me by lazy { Copias.dono(this) }
    private val pkg by lazy { intent.getStringExtra("pacote").orEmpty() }
    private var ear: BroadcastReceiver? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (!dpm.isProfileOwnerApp(packageName)) return finish()
        if (b != null) return   // girou a tela no meio: o pedido já está andando
        if (Copias.inside(this).getInt("versao", 0) != BuildConfig.VERSION_CODE) Copias.prepare(this)
        when (intent.getStringExtra("o que")) {
            "abrir" -> launch()
            "avisar" -> { val on = intent.getBooleanExtra("avisar", false); keep("avisam", on); if (!Copias.quiet(this, pkg, on)) settings(); end(true) }
            "quem" -> end(true)
            "instalar" -> install()
            "apagar" -> remove()
            "zerar" -> ask("Apagar todas as cópias?", "Tudo o que está dentro delas (contas, conversas e arquivos) será apagado e não volta. Os apps originais continuam como estão.", "Apagar tudo", { end(false) }) {
                setResult(RESULT_OK); runCatching { dpm.wipeData(0) }.onFailure { android.util.Log.w("Orbita", "perfil não apagado", it); end(false) } }
            else -> finish()
        }
    }
    override fun onDestroy() { super.onDestroy(); ear?.let { runCatching { unregisterReceiver(it) } } }

    private fun end(ok: Boolean) { if (isFinishing) return; setResult(if (ok) RESULT_OK else RESULT_CANCELED, Intent().putExtra("quem", Process.myUserHandle()).putExtra("copias", Copias.set(this, "copias").toTypedArray()).putExtra("avisam", Copias.set(this, "avisam").toTypedArray()).putExtra("pacote", pkg).putExtra("o que", intent.getStringExtra("o que"))); finish() }
    private fun keep(k: String, on: Boolean) { val s = Copias.set(this, k); Copias.inside(this).edit().putStringSet(k, if (on) s + pkg else s - pkg).commit() }
    private fun launch() {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return end(false)
        end(runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) }.isSuccess)   // não fica na lista de recentes
    }
    /** Onde o Órbita não manda nos avisos (antes do Android 13, por exemplo), abre a chave do próprio Android. */
    private fun settings() { runCatching { startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    /** A cópia nasce calada. */
    private fun made() { keep("copias", true); Copias.quiet(this, pkg, false); end(true) }
    private fun gone() { keep("copias", false); keep("avisam", false); end(true) }
    private fun here() = packageManager.getLaunchIntentForPackage(pkg) != null
    private fun ask(t: String, m: String, yes: String, no: () -> Unit, run: () -> Unit) { if (!isFinishing) AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton(yes) { _, _ -> run() }.setNegativeButton("Cancelar") { _, _ -> no() }.setOnCancelListener { no() }.show() }

    @Suppress("DEPRECATION")
    private fun install() {
        if (here()) return made()
        // App que veio com o celular já está no sistema: basta ligar.
        if (intent.getBooleanExtra("sistema", false)) { runCatching { dpm.enableSystemApp(me, pkg) }; return if (here()) made() else refused() }
        // Só na primeira vez. Pedida antes, porque no meio da instalação o Android perde o pedido na volta.
        if (!packageManager.canRequestPackageInstalls()) return ask("Só na primeira vez", "O Android precisa da sua autorização para o Órbita criar as cópias. Na próxima tela, ligue a chave e volte.", "Continuar", { end(false) }) {
            runCatching { startActivityForResult(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)), 3) }.onFailure { byInstaller() } }
        byInstaller()
    }
    @Suppress("DEPRECATION")
    private fun byInstaller() {
        // O instalador do Android aproveita o app que já está no aparelho, sem gastar espaço com outro igual.
        runCatching { startActivityForResult(Intent(Intent.ACTION_INSTALL_PACKAGE, Uri.fromParts("package", pkg, null)).putExtra(Intent.EXTRA_RETURN_RESULT, true), 1) }.onFailure { byParts() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(r: Int, code: Int, i: Intent?) {
        when (r) {
            1 -> if (here()) made() else ask("A cópia ainda não foi feita", "Se você não cancelou, este celular recusou o primeiro jeito. Dá para tentar de outro.", "Tentar de outro jeito", { end(false) }) { byParts() }
            2 -> if (here()) end(false) else gone()
            3 -> if (packageManager.canRequestPackageInstalls()) byInstaller() else end(false)
        }
    }

    /** Segundo jeito: entrega ao instalador os arquivos do próprio app. */
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Suppress("DEPRECATION")
    private fun byParts() {
        val parts = intent.getStringArrayExtra("partes")?.map { File(it) }.orEmpty(); val done = "$packageName.COPIA_PRONTA"
        if (parts.isEmpty()) return end(false)
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {
            when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { runCatching { startActivity(it) } }
                PackageInstaller.STATUS_SUCCESS -> made()
                PackageInstaller.STATUS_FAILURE_ABORTED -> end(false)
                else -> { android.util.Log.w("Orbita", "cópia recusada: $s ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"); refused() }
            } } }
        ear = r; if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, IntentFilter(done), RECEIVER_NOT_EXPORTED) else registerReceiver(r, IntentFilter(done))
        Thread {
            runCatching {
                val pi = packageManager.packageInstaller; val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(pkg); setSize(parts.sumOf { it.length() }) })
                pi.openSession(id).use { s ->
                    for ((n, f) in parts.withIndex()) s.openWrite("$n.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
                    s.commit(PendingIntent.getBroadcast(this, id, Intent(done).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
                }
            }.onFailure { android.util.Log.w("Orbita", "cópia não instalada", it); runOnUiThread { refused() } }
        }.start()
    }
    private fun refused() { if (!isFinishing) AlertDialog.Builder(this).setTitle("Não deu para duplicar").setMessage("Este celular ou este app não aceitou a cópia.").setPositiveButton("OK") { _, _ -> end(false) }.setOnCancelListener { end(false) }.show() }

    @Suppress("DEPRECATION")
    private fun remove() {
        val system = runCatching { packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false)
        // App que veio com o celular não sai do espaço: apaga tudo o que há nele e tira da lista.
        if (system) { runCatching { dpm.clearApplicationUserData(me, pkg, mainExecutor) { _, ok -> if (ok) gone() else end(false) } }.onFailure { end(false) }; return }
        runCatching { startActivityForResult(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.fromParts("package", pkg, null)).putExtra(Intent.EXTRA_RETURN_RESULT, true), 2) }.onFailure { end(false) }
    }
}
