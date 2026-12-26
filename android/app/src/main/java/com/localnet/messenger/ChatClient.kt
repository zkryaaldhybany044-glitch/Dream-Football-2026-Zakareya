package com.localnet.messenger

import io.socket.client.IO
import io.socket.client.Socket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class ChatUser(val id: String, val username: String)

data class ChatMessage(
    val id: Long,
    val senderId: String,
    val senderName: String,
    val recipientId: String?,
    val body: String,
    val createdAt: String
)

data class ChatState(
    val connected: Boolean = false,
    val status: String = "غير متصل",
    val currentUserId: String = "",
    val currentUsername: String = "",
    val onlineUsers: List<ChatUser> = emptyList(),
    val publicMessages: List<ChatMessage> = emptyList(),
    val privateMessages: List<ChatMessage> = emptyList(),
    val activeUserId: String? = null,
    val error: String? = null
)

class ChatClient {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state

    private var socket: Socket? = null

    fun connect(username: String, userId: String) {
        disconnect()
        _state.value = ChatState(
            status = "جارٍ الاتصال بالخادم المحلي...",
            currentUserId = userId,
            currentUsername = username
        )

        try {
            val s = IO.socket(ChatConfig.SERVER_URL)
            socket = s

            s.on(Socket.EVENT_CONNECT) {
                s.emit(
                    "user:register",
                    JSONObject().put("username", username).put("userId", userId)
                )
            }
            s.on("user:registered") { args ->
                val data = args.firstOrNull() as? JSONObject ?: return@on
                if (data.optBoolean("ok")) {
                    _state.update {
                        it.copy(
                            connected = true,
                            status = "متصل بالشبكة المحلية",
                            error = null
                        )
                    }
                }
            }
            s.on("users:online") { args ->
                val array = args.firstOrNull() as? JSONArray ?: return@on
                val users = parseUsers(array)
                _state.update { it.copy(onlineUsers = users) }
            }
            s.on("chat:history") { args ->
                val array = args.firstOrNull() as? JSONArray ?: return@on
                _state.update { it.copy(publicMessages = parseMessages(array)) }
            }
            s.on("chat:private-history") { args ->
                val data = args.firstOrNull() as? JSONObject ?: return@on
                val array = data.optJSONArray("messages") ?: JSONArray()
                _state.update { it.copy(privateMessages = parseMessages(array)) }
            }
            s.on("chat:new") { args ->
                val data = args.firstOrNull() as? JSONObject ?: return@on
                val message = parseMessage(data) ?: return@on
                _state.update { current ->
                    if (message.recipientId == null) {
                        current.copy(publicMessages = appendUnique(current.publicMessages, message))
                    } else {
                        val active = current.activeUserId
                        val isCurrentConversation =
                            active != null && (message.senderId == active || message.recipientId == active)
                        if (isCurrentConversation) {
                            current.copy(privateMessages = appendUnique(current.privateMessages, message))
                        } else {
                            current
                        }
                    }
                }
            }
            s.on("chat:error") { args ->
                val data = args.firstOrNull() as? JSONObject
                val message = data?.optString("message").orEmpty().ifBlank { "حدث خطأ في الاتصال" }
                _state.update { it.copy(error = message, status = message) }
            }
            s.on("connect_error") {
                _state.update { it.copy(connected = false, status = "تعذر الوصول إلى الخادم") }
            }
            s.on(Socket.EVENT_DISCONNECT) {
                _state.update { it.copy(connected = false, status = "انقطع الاتصال - تجري إعادة المحاولة") }
            }

            s.connect()
        } catch (error: Exception) {
            _state.update { it.copy(connected = false, status = "خطأ في إعداد الاتصال: ${error.message}") }
        }
    }

    fun openPublicChat() {
        _state.update { it.copy(activeUserId = null, error = null) }
    }

    fun openPrivateChat(user: ChatUser) {
        _state.update { it.copy(activeUserId = user.id, privateMessages = emptyList(), error = null) }
        socket?.emit("chat:load-private", JSONObject().put("targetId", user.id))
    }

    fun sendPublic(body: String) {
        socket?.emit("chat:send", JSONObject().put("body", body))
    }

    fun sendPrivate(body: String, targetId: String) {
        socket?.emit(
            "chat:send",
            JSONObject().put("body", body).put("recipientId", targetId)
        )
    }

    fun disconnect() {
        socket?.off()
        socket?.disconnect()
        socket = null
    }

    private fun parseUsers(array: JSONArray): List<ChatUser> {
        val result = mutableListOf<ChatUser>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("id")
            val name = item.optString("username")
            if (id.isNotBlank() && name.isNotBlank()) result.add(ChatUser(id, name))
        }
        return result
    }

    private fun parseMessages(array: JSONArray): List<ChatMessage> {
        val result = mutableListOf<ChatMessage>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            parseMessage(item)?.let(result::add)
        }
        return result
    }

    private fun parseMessage(item: JSONObject): ChatMessage? {
        val id = item.optLong("id")
        val senderId = item.optString("sender_id", item.optString("senderId"))
        val senderName = item.optString("sender_name", item.optString("senderName"))
        val body = item.optString("body")
        if (senderId.isBlank() || body.isBlank()) return null
        val recipient = item.optString("recipient_id", item.optString("recipientId"))
            .takeIf { it.isNotBlank() && it != "null" }
        return ChatMessage(
            id = id,
            senderId = senderId,
            senderName = senderName,
            recipientId = recipient,
            body = body,
            createdAt = item.optString("created_at", item.optString("createdAt"))
        )
    }

    private fun appendUnique(list: List<ChatMessage>, message: ChatMessage): List<ChatMessage> {
        if (list.any { it.id == message.id }) return list
        return (list + message).takeLast(200)
    }
}
