package io.github.slackin.slapster.source

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

fun Server.toJson(): JSONObject = JSONObject()
    .put("protocol", protocol.name)
    .put("address", address)
    .putOpt("name", name)
    .putOpt("location", location)

/** Throws [JSONException] if it isn't a server. */
fun JSONObject.toServer(): Server = Server(
    Protocol.entries.firstOrNull { it.name == getString("protocol") } ?: throw JSONException("Unknown protocol"),
    getString("address"),
    stringOrNull("name"),
    stringOrNull("location"),
)

fun SourceEntry.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("name", name)
    .put("folder", isFolder)
    .putOpt("size", sizeBytes)

fun JSONObject.toSourceEntry(): SourceEntry =
    SourceEntry(getString("id"), getString("name"), getBoolean("folder"), if (has("size")) getLong("size") else null)

fun List<String>.toJson(): JSONArray = JSONArray(this)

fun JSONArray.toStrings(): List<String> = (0 until length()).map(::getString)

fun JSONArray.toObjects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

private fun JSONObject.stringOrNull(key: String): String? = if (has(key)) getString(key) else null
