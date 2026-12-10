package moozu.playerbox.core

import org.json.JSONObject
import java.io.File

/** 播放盒状态持久化（Android：Context.filesDir 下的文件） */
interface Storage {
    fun load(): JSONObject?
    fun save(state: JSONObject)
}

class MemoryStorage : Storage {
    @Volatile
    var saved: JSONObject? = null
    override fun load(): JSONObject? = saved?.let { JSONObject(it.toString()) }
    override fun save(state: JSONObject) {
        saved = JSONObject(state.toString())
    }
}

/** 文件存储：先写临时文件再原子改名，断电不会留下半个文件 */
class FileStorage(private val file: File) : Storage {
    override fun load(): JSONObject? = if (file.exists()) JSONObject(file.readText()) else null

    override fun save(state: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(state.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
