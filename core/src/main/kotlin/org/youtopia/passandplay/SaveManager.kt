package org.youtopia.passandplay

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.files.FileHandle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Disk-backed list of pass-and-play save slots.
 *
 * Files live in the app's **private internal storage** at `saves/<id>.json` (i.e.
 * [com.badlogic.gdx.Files.local], which on Android is `Context.getFilesDir()`). We don't use the
 * default external path because on Android 13 with `targetSdk=34` scoped storage forbids writes
 * to public external storage without `MANAGE_EXTERNAL_STORAGE`. Internal storage is always
 * writable by the app, no permission required.
 *
 * Each save is one [PassAndPlaySave] serialised with kotlinx.serialization. The API is
 * intentionally minimal: list / load / save / delete. Auto-save in the coordinator keeps
 * overwriting the same slot id throughout one session.
 */
object SaveManager {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    private fun savesDir(): FileHandle {
        val dir = Gdx.files.local("saves")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun saveFile(id: String): FileHandle = Gdx.files.local("saves/$id.json")

    fun list(): List<PassAndPlaySave> {
        val dir = runCatching { savesDir() }.getOrNull() ?: return emptyList()
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.list(".json")
            .mapNotNull { handle ->
                runCatching { json.decodeFromString<PassAndPlaySave>(handle.readString()) }.getOrNull()
            }
            .sortedByDescending { it.updatedAt }
    }

    fun load(id: String): PassAndPlaySave? {
        val handle = saveFile(id)
        if (!handle.exists()) return null
        return runCatching { json.decodeFromString<PassAndPlaySave>(handle.readString()) }.getOrNull()
    }

    fun save(save: PassAndPlaySave) {
        runCatching {
            savesDir() // ensure parent exists
            saveFile(save.id).writeString(json.encodeToString(save), false)
        }.onFailure { Gdx.app.error("SaveManager", "Failed to write save ${save.id}", it) }
    }

    fun delete(id: String) {
        val handle = saveFile(id)
        if (handle.exists()) handle.delete()
    }

    /** Generate a fresh, filename-safe id for a brand-new game. */
    fun newId(): String = "game-${System.currentTimeMillis()}"
}
