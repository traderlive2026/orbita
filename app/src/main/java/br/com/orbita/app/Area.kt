package br.com.orbita.app

import java.io.File

/** O que foi copiado ou recortado, no aparelho ou no Drive. Vale só enquanto o app está aberto. */
object Area {
    var files: List<File> = emptyList()
    var drive: List<Gdrive.Item> = emptyList()
    var cut = false
    var session: Gdrive? = null
    fun clear() { files = emptyList(); drive = emptyList() }
}
