package br.com.orbita.app

import java.io.File

/** O que foi copiado ou recortado, no aparelho ou no Drive. Vale só enquanto o app está aberto. */
object Area {
    var files: List<File> = emptyList()
    var drive: List<Gdrive.Item> = emptyList()
    var cut = false
    var session: Gdrive? = null
    var account = ""          // de que conta do Drive vieram os itens copiados
    var dav: List<Dav.Item> = emptyList()
    var server: Dav? = null
    var serverKey = ""
    val any get() = files.isNotEmpty() || drive.isNotEmpty() || dav.isNotEmpty()
    /** Quantas telas do Órbita (arquivos, Nuvem, Drive) estão abertas agora. */
    private var showing = 0
    fun shown() { showing++ }
    /** Passar dos arquivos para a Nuvem não é sair do app. Saindo de verdade, o que veio da pasta oculta é esquecido. */
    fun hidden(a: android.app.Activity) {
        showing = maxOf(0, showing - 1)
        if (showing == 0 && !a.isChangingConfigurations) dropSecret(a)
    }
    fun dropSecret(a: android.app.Activity) { if (files.any { Core.inside(it, a.filesDir) }) files = emptyList() }
    fun clear() { files = emptyList(); drive = emptyList(); dav = emptyList() }
}
