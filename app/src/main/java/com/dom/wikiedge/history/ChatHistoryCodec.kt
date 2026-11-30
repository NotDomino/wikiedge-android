package com.dom.wikiedge.history

import com.dom.wikiedge.ui.chat.MessageRole
import com.dom.wikiedge.zim.ToolEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-JVM `org.json` codec for [ChatHistorySnapshot].
 * Gracefully skips malformed records so a partial/older file never crashes startup.
 */
object ChatHistoryCodec {
    private const val SCHEMA_VERSION = 3

    fun encode(snapshot: ChatHistorySnapshot): String {
        val root = JSONObject()
        root.put("version", SCHEMA_VERSION)

        val foldersArr = JSONArray()
        for (folder in snapshot.folders) {
            foldersArr.put(
                JSONObject()
                    .put("id", folder.id)
                    .put("name", folder.name)
                    .put("createdAtMs", folder.createdAtMs)
            )
        }
        root.put("folders", foldersArr)

        val sessionsArr = JSONArray()
        for (session in snapshot.sessions) {
            sessionsArr.put(encodeSession(session))
        }
        root.put("sessions", sessionsArr)
        return root.toString()
    }

    fun decode(raw: String?): ChatHistorySnapshot {
        if (raw.isNullOrBlank()) return ChatHistorySnapshot()
        return runCatching {
            val root = JSONObject(raw)
            val folders = buildList {
                val arr = root.optJSONArray("folders") ?: return@buildList
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        add(
                            HistoryFolder(
                                id = id,
                                name = name,
                                createdAtMs = obj.optLong("createdAtMs", 0L),
                            )
                        )
                    }
                }
            }

            val fileVersion = root.optInt("version", 1)
            val validFolderIds = folders.map { it.id }.toSet()
            val sessions = buildList {
                val arr = root.optJSONArray("sessions") ?: return@buildList
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    decodeSession(obj, validFolderIds, recomputeSummary = fileVersion < SCHEMA_VERSION)?.let { add(it) }
                }
            }.sortedByDescending { it.updatedAtMs }

            ChatHistorySnapshot(folders = folders, sessions = sessions)
        }.getOrElse { ChatHistorySnapshot() }
    }

    private fun encodeSession(session: ChatSessionRecord): JSONObject {
        val obj = JSONObject()
            .put("id", session.id)
            .put("createdAtMs", session.createdAtMs)
            .put("updatedAtMs", session.updatedAtMs)
            .put("folderId", session.folderId ?: JSONObject.NULL)
            .put("customTitle", session.customTitle ?: JSONObject.NULL)

        val sum = session.summary
        val sumObj = JSONObject()
            .put("headline", sum.headline)
            .put("mainTopic", sum.mainTopic)
            .put("subtopics", JSONArray(sum.subtopics))
            .put("sourcesUsed", JSONArray(sum.sourcesUsed))
            .put("turnCount", sum.turnCount)
        obj.put("summary", sumObj)

        val msgsArr = JSONArray()
        for (msg in session.messages) {
            msgsArr.put(encodeMessage(msg))
        }
        obj.put("messages", msgsArr)
        return obj
    }

    private fun decodeSession(
        obj: JSONObject,
        validFolderIds: Set<String>,
        recomputeSummary: Boolean = false,
    ): ChatSessionRecord? {
        val id = obj.optString("id").trim()
        if (id.isEmpty()) return null
        val createdAt = obj.optLong("createdAtMs", 0L)
        val updatedAt = obj.optLong("updatedAtMs", createdAt)
        val rawFolderId = if (obj.isNull("folderId")) null else obj.optString("folderId").trim().ifEmpty { null }
        val folderId = rawFolderId?.takeIf { it in validFolderIds }
        val customTitle = if (obj.isNull("customTitle")) null else obj.optString("customTitle").trim().ifEmpty { null }

        val messages = buildList {
            val arr = obj.optJSONArray("messages") ?: return@buildList
            for (i in 0 until arr.length()) {
                val mObj = arr.optJSONObject(i) ?: continue
                decodeMessage(mObj)?.let { add(it) }
            }
        }
        if (messages.isEmpty()) return null

        val sumObj = obj.optJSONObject("summary")
        val summary = if (!recomputeSummary && sumObj != null) {
            val mainTopic = sumObj.optString("mainTopic").trim()
            val headline = sumObj.optString("headline").trim().ifEmpty { mainTopic }
            if (headline.isNotEmpty() && mainTopic.isNotEmpty()) {
                ChatSessionSummary(
                    headline = headline,
                    mainTopic = mainTopic,
                    subtopics = decodeStringList(sumObj.optJSONArray("subtopics")),
                    sourcesUsed = decodeStringList(sumObj.optJSONArray("sourcesUsed")),
                    turnCount = sumObj.optInt("turnCount", messages.count { it.role == MessageRole.USER }),
                )
            } else {
                ChatSummaryGenerator.summarize(messages)
            }
        } else {
            ChatSummaryGenerator.summarize(messages)
        }

        return ChatSessionRecord(
            id = id,
            createdAtMs = createdAt,
            updatedAtMs = updatedAt,
            folderId = folderId,
            customTitle = customTitle,
            summary = summary,
            messages = messages,
        )
    }

    private fun encodeMessage(msg: SavedChatMessage): JSONObject {
        val eventsArr = JSONArray()
        for (ev in msg.toolEvents) {
            val argsObj = JSONObject()
            for ((k, v) in ev.arguments) {
                argsObj.put(k, v)
            }
            eventsArr.put(
                JSONObject()
                    .put("toolName", ev.toolName)
                    .put("arguments", argsObj)
                    .put("resultPreview", ev.resultPreview)
                    .put("sources", JSONArray(ev.sources))
                    .put("isError", ev.isError)
            )
        }
        return JSONObject()
            .put("id", msg.id)
            .put("role", msg.role.name)
            .put("text", msg.text)
            .put("toolEvents", eventsArr)
            .put("isError", msg.isError)
            .put("timestampMs", msg.timestampMs)
    }

    private fun decodeMessage(obj: JSONObject): SavedChatMessage? {
        val id = obj.optString("id").trim()
        val roleStr = obj.optString("role").trim()
        val role = runCatching { MessageRole.valueOf(roleStr) }.getOrNull() ?: return null
        val text = obj.optString("text", "")
        val events = buildList {
            val arr = obj.optJSONArray("toolEvents") ?: return@buildList
            for (i in 0 until arr.length()) {
                val eObj = arr.optJSONObject(i) ?: continue
                val toolName = eObj.optString("toolName").trim()
                if (toolName.isEmpty()) continue
                val argsMap = LinkedHashMap<String, String>()
                val aObj = eObj.optJSONObject("arguments")
                if (aObj != null) {
                    val keys = aObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        argsMap[k] = aObj.optString(k, "")
                    }
                }
                add(
                    ToolEvent(
                        toolName = toolName,
                        arguments = argsMap,
                        resultPreview = eObj.optString("resultPreview", ""),
                        sources = decodeStringList(eObj.optJSONArray("sources")),
                        isError = eObj.optBoolean("isError", false),
                    )
                )
            }
        }
        return SavedChatMessage(
            id = id.ifEmpty { java.util.UUID.randomUUID().toString() },
            role = role,
            text = text,
            toolEvents = events,
            isError = obj.optBoolean("isError", false),
            timestampMs = obj.optLong("timestampMs", 0L),
        )
    }

    private fun decodeStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }
}
