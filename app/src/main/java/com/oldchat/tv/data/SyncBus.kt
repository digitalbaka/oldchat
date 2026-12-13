package com.oldchat.tv.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject

/** 同步事件（长轮询 -> 本地库 -> UI 增量刷新）。 */
data class SyncEvent(val kind: Int, val chatId: Long, val payload: JSONObject?)

/** 全局事件总线：不做高频全量刷新，只通知本地库已变更。 */
object SyncBus {
    private val _events = MutableSharedFlow<SyncEvent>(extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    private val _connection = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val connection = _connection.asSharedFlow()

    fun emit(event: SyncEvent) {
        _events.tryEmit(event)
    }

    fun connected(value: Boolean) {
        _connection.tryEmit(value)
    }
}

/** token 失效事件：由任意页面捕获后统一回登录页。 */
object AuthBus {
    private val _expired = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val expired = _expired.asSharedFlow()
    fun notifyExpired() {
        _expired.tryEmit(Unit)
    }
}
