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
    fun clear() { files = emptyList(); drive = emptyList(); dav = emptyList() }
}
