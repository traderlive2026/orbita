package br.com.orbita.app

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** As contas de nuvem guardadas. A senha já chega aqui cifrada; o Google não tem senha no app. */
class Conta(val tipo: String, val servidor: String, val usuario: String, val senha: String = "", val pin: String = "") {
    val nome get() = when (tipo) {
        "drive" -> "Google Drive · $usuario"
        "nextcloud" -> "Nextcloud · $usuario · ${host()}"
        else -> "TrueNAS / WebDAV · $usuario · ${host()}"
    }
    private fun host() = servidor.substringAfter("://").substringBefore('/')
    fun same(o: Conta) = tipo == o.tipo && servidor == o.servidor && usuario == o.usuario
}

object Contas {
    fun list(p: SharedPreferences): List<Conta> {
        val saved = p.getString("contas", null)
        // Quem já tinha entrado no Nextcloud numa versão anterior não precisa entrar de novo.
        if (saved == null) return p.getString("senha", null)?.let { listOf(Conta("nextcloud", p.getString("servidor", "")!!, p.getString("usuario", "")!!, it)) } ?: emptyList()
        val a = JSONArray(saved)
        return (0 until a.length()).map { val o = a.getJSONObject(it); Conta(o.getString("tipo"), o.optString("servidor"), o.getString("usuario"), o.optString("senha"), o.optString("pin")) }
    }
    private fun store(p: SharedPreferences, l: List<Conta>) {
        val a = JSONArray()
        for (c in l) a.put(JSONObject().put("tipo", c.tipo).put("servidor", c.servidor).put("usuario", c.usuario).put("senha", c.senha).put("pin", c.pin))
        p.edit().clear().putString("contas", a.toString()).apply()
    }
    fun add(p: SharedPreferences, c: Conta) = store(p, list(p).filterNot { it.same(c) } + c)
    fun remove(p: SharedPreferences, c: Conta) = store(p, list(p).filterNot { it.same(c) })
}
