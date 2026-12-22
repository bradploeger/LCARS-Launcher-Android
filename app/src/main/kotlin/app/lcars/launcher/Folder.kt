package app.lcars.launcher

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A named group of apps in the side column. [color] is an index into [Palette.buttons]. */
data class Folder(val id: String, val name: String, val color: Int, val apps: List<String> = emptyList())

fun foldersToJson(folders: List<Folder>): String = JSONArray().apply {
    for (f in folders) {
        put(JSONObject().put("id", f.id).put("name", f.name).put("color", f.color).put("apps", JSONArray(f.apps)))
    }
}.toString()

fun foldersFromJson(json: String): List<Folder> = try {
    val array = JSONArray(json)
    List(array.length()) { i ->
        val f = array.getJSONObject(i)
        val apps = f.getJSONArray("apps")
        Folder(f.getString("id"), f.getString("name"), f.getInt("color"), List(apps.length()) { apps.getString(it) })
    }
} catch (e: JSONException) {
    emptyList()
}

/**
 * [list] with [key] swapped with its neighbor among the [visible] ones. Entries that are not
 * visible, such as an uninstalled app, keep their places.
 */
fun <T> moved(list: List<T>, key: T, step: Int, visible: List<T> = list): List<T> {
    val other = visible.getOrNull(visible.indexOf(key) + step) ?: return list
    val from = list.indexOf(key)
    val to = list.indexOf(other)
    if (from < 0 || to < 0) return list
    return list.toMutableList().also { it[from] = other; it[to] = key }
}
