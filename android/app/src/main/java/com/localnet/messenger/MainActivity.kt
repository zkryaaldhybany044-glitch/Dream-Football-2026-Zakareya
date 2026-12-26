package com.localnet.messenger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val chatClient = ChatClient()
    private lateinit var deviceId: String
    private lateinit var preferences: android.content.SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = getSharedPreferences("local_messenger", MODE_PRIVATE)
        deviceId = preferences.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            preferences.edit().putString("device_id", it).apply()
        }
        val savedName = preferences.getString("username", "") ?: ""

        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    MessengerScreen(
                        client = chatClient,
                        initialName = savedName,
                        onConnect = { name ->
                            preferences.edit().putString("username", name).apply()
                            chatClient.connect(name, deviceId)
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        chatClient.disconnect()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessengerScreen(
    client: ChatClient,
    initialName: String,
    onConnect: (String) -> Unit
) {
    val state by client.state.collectAsState()
    var username by remember { mutableStateOf(initialName) }
    var draft by remember { mutableStateOf("") }
    val activeUser = state.onlineUsers.firstOrNull { it.id == state.activeUserId }
    val displayedMessages = if (state.activeUserId == null) state.publicMessages else state.privateMessages

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("دردشة الشبكة", style = MaterialTheme.typography.titleLarge)
                        Text(
                            state.status,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.connected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { padding ->
        if (!state.connected) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("مرحباً بك في شبكة الدردشة", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                Text("أدخل اسماً ليظهر للمستخدمين الآخرين")
                Spacer(Modifier.height(20.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it.take(32) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("اسم المستخدم") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (username.trim().length >= 2) onConnect(username.trim())
                    })
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { if (username.trim().length >= 2) onConnect(username.trim()) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = username.trim().length >= 2
                ) { Text("دخول إلى الدردشة") }
                state.error?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "يجب أن تكون متصلاً بشبكة Wi-Fi التابعة للخدمة.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = state.activeUserId == null,
                        onClick = { client.openPublicChat() },
                        label = { Text("المجموعة العامة") }
                    )
                    state.onlineUsers.filter { it.id != state.currentUserId }.forEach { user ->
                        Spacer(Modifier.width(6.dp))
                        FilterChip(
                            selected = state.activeUserId == user.id,
                            onClick = { client.openPrivateChat(user) },
                            label = { Text(user.username) }
                        )
                    }
                }

                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val conversationTitle = when {
                        state.activeUserId == null -> "المحادثة العامة"
                        activeUser != null -> "محادثة خاصة مع ${activeUser.username}"
                        else -> "محادثة خاصة"
                    }
                    Text(conversationTitle, style = MaterialTheme.typography.titleMedium)
                    Text("${state.onlineUsers.size} متصل", style = MaterialTheme.typography.labelMedium)
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                    reverseLayout = false
                ) {
                    items(displayedMessages, key = { it.id }) { message ->
                        val mine = message.senderId == state.currentUserId
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            horizontalAlignment = if (mine) Alignment.End else Alignment.Start
                        ) {
                            Surface(
                                color = if (mine) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(Modifier.widthIn(max = 300.dp).padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    if (!mine) {
                                        Text(message.senderName, style = MaterialTheme.typography.labelSmall)
                                        Spacer(Modifier.height(2.dp))
                                    }
                                    Text(message.body)
                                }
                            }
                        }
                    }
                }

                state.error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(2000) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("اكتب رسالة...") },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            val text = draft.trim()
                            if (text.isNotEmpty()) {
                                if (state.activeUserId == null) client.sendPublic(text)
                                else client.sendPrivate(text, state.activeUserId!!)
                                draft = ""
                            }
                        })
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val text = draft.trim()
                            if (text.isNotEmpty()) {
                                if (state.activeUserId == null) client.sendPublic(text)
                                else client.sendPrivate(text, state.activeUserId!!)
                                draft = ""
                            }
                        },
                        enabled = draft.trim().isNotEmpty()
                    ) { Text("إرسال") }
                }
            }
        }
    }
}
