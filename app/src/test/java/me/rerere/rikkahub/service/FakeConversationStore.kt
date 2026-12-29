package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.model.Conversation

/** 记录每次落库的内存实现，测试可在提交前后挂起或抛错 */
class FakeConversationStore(var persisted: Conversation? = null) : ConversationStore {
    val writes = mutableListOf<Pair<Conversation?, Conversation>>()
    val fullSyncWrites = mutableListOf<Conversation>()
    var beforeWrite: suspend () -> Unit = {}
    var afterWrite: suspend () -> Unit = {}
    var saveImage: suspend (ByteArray) -> String? = { error("Unexpected inline image") }

    override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }

    override suspend fun saveGeneratedImage(bytes: ByteArray): String? = saveImage(bytes)

    override suspend fun write(previous: Conversation?, current: Conversation, forceFullSync: Boolean) {
        beforeWrite()
        writes.add(previous to current)
        if (forceFullSync) fullSyncWrites.add(current)
        persisted = current
        afterWrite()
    }
}
