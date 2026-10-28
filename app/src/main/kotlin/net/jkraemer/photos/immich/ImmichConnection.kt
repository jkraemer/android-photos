package net.jkraemer.photos.immich

import java.io.File
import org.json.JSONObject

/**
 * [serverUrl] has no trailing slash, e.g. `https://immich.example.org`. Its
 * text leaves out [apiKey]: it tags OkHttp requests, whose own text lists their tags.
 */
data class ImmichConnection(val serverUrl: String, val apiKey: String) {
    override fun toString() = "ImmichConnection(serverUrl=$serverUrl, apiKey=***)"
}

/** Keeps the connection in [dir] (the app passes `noBackupFilesDir`, so the key never reaches a backup). */
class ConnectionStore(dir: File) {
    private val file = File(dir, "immich-connection.json")

    fun load(): ImmichConnection? {
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText())
            ImmichConnection(json.getString("serverUrl"), json.getString("apiKey"))
        }.getOrNull()
    }

    fun save(c: ImmichConnection) {
        file.writeText(JSONObject().put("serverUrl", c.serverUrl).put("apiKey", c.apiKey).toString())
    }

    fun clear() {
        file.delete()
    }
}
