package dev.postbox.android.data

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

data class SlackThreadSummary(
    val root: MessageItem,
    val replies: List<MessageItem>,
    val lastReplyTs: String,
)

data class EmojiCategory(val title: String, val emojis: List<String>)

object ThreadHelpers {
    private const val REPLY_QUOTE_MAX_CHARS = 160
    private val URL_REGEX = Regex("""https?://[^\s<>()\[\]"']+""", RegexOption.IGNORE_CASE)
    private val TRAILING_PUNCT = setOf('.', ',', '!', '?', ';', ':', ')', ']', '}')

    val DEFAULT_RECENT_EMOJIS: List<String> = listOf("👍", "❤️", "😂", "🔥", "🎉", "👀")

    val QUICK_REACTIONS: List<String> = listOf("👍", "❤️", "😂", "😮", "😢", "🙏", "🔥", "🎉")

    val EMOJI_CATEGORIES: List<EmojiCategory> = listOf(
        EmojiCategory(
            "Smileys",
            listOf("😄", "😂", "😊", "😍", "🤔", "😮", "😢", "😭", "😎", "🥳", "😅", "🤯"),
        ),
        EmojiCategory(
            "Gestures",
            listOf("👍", "👎", "👏", "🙌", "🙏", "👋", "👌", "💪", "🤝", "✌️", "👀", "🫡"),
        ),
        EmojiCategory(
            "Symbols & Objects",
            listOf("❤️", "🔥", "🎉", "🚀", "✅", "⭐", "💯", "✨", "⚡", "📌", "☕", "🍵"),
        ),
    )

    fun newClientId(): String = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.ROOT)

    fun isValidClientId(id: String): Boolean =
        id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }

    fun stripMsgAccountPrefix(id: String): String {
        val colon = id.indexOf(':')
        if (colon <= 0 || colon == id.lastIndex) return id
        val prefix = id.substring(0, colon)
        val valid = prefix.all { it.isLetterOrDigit() || it == '_' || it == '-' }
        return if (valid) id.substring(colon + 1) else id
    }

    fun splitLeadingReplyQuote(body: String): Pair<String?, String> {
        val lines = body.split('\n').map { it.removeSuffix("\r") }
        if (lines.isEmpty() || quoteLineText(lines[0]) == null) return null to body
        val parts = mutableListOf<String>()
        var idx = 0
        while (idx < lines.size) {
            val text = quoteLineText(lines[idx]) ?: break
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) parts += trimmed
            idx += 1
        }
        if (idx < lines.size && lines[idx].isBlank()) idx += 1
        val remaining = lines.drop(idx).joinToString("\n")
        return parts.joinToString(" ") to remaining
    }

    fun resolveQuotedMessages(messages: List<MessageItem>): List<MessageItem> {
        val byExact = messages.associateBy { it.msgId }
        val byStripped = mutableMapOf<String, MessageItem>()
        for (msg in messages) {
            byStripped.putIfAbsent(stripMsgAccountPrefix(msg.msgId), msg)
        }
        return messages.map { msg ->
            if (msg.quoted != null) return@map msg
            val (inlineQuote, cleanBody) = splitLeadingReplyQuote(msg.body)
            val replyId = msg.replyToId?.takeIf { it.isNotEmpty() }
            if (replyId == null && inlineQuote == null) return@map msg
            val parent = replyId?.let { id ->
                val bare = stripMsgAccountPrefix(id)
                byExact[id] ?: byExact[bare] ?: byStripped[bare]
            }
            val sender = parent?.senderName?.trim()?.takeIf { it.isNotEmpty() && it != "message" }
            val inline = inlineQuote?.trim()?.takeIf { it.isNotEmpty() }
            val parentText = parent?.let(::parentSnippet)?.takeIf { it.isNotEmpty() }
            val snippet = truncateQuote(inline ?: parentText ?: "Original message")
            val targetId = parent?.msgId ?: replyId.orEmpty()
            msg.copy(
                body = cleanBody,
                quoted = QuotedReply(msgId = targetId, senderName = sender, snippet = snippet),
            )
        }
    }

    fun buildSlackThreads(messages: List<MessageItem>): Pair<List<MessageItem>, Map<String, SlackThreadSummary>> {
        val byId = messages.associateBy { it.msgId }
        val repliesByRoot = linkedMapOf<String, MutableList<MessageItem>>()
        for (msg in messages) {
            val rootId = slackThreadRoot(msg, byId) ?: continue
            repliesByRoot.getOrPut(rootId) { mutableListOf() }.add(msg)
        }
        val summaries = linkedMapOf<String, SlackThreadSummary>()
        for ((rootId, replies) in repliesByRoot) {
            val root = byId[rootId] ?: continue
            summaries[rootId] = SlackThreadSummary(
                root = root,
                replies = replies,
                lastReplyTs = replies.last().ts,
            )
        }
        val mainChannel = messages.filter { msg ->
            val rootId = slackThreadRoot(msg, byId)
            rootId == null || msg.replyBroadcast ||
                (msg.fromMe && (msg.readStatus == MessageReadStatus.Sending || msg.readStatus == MessageReadStatus.Failed))
        }
        return mainChannel to summaries
    }

    fun slackThreadMessages(messages: List<MessageItem>, rootMsgId: String): Pair<MessageItem?, List<MessageItem>> {
        val byId = messages.associateBy { it.msgId }
        val root = byId[rootMsgId]
        val replies = messages.filter { msg ->
            msg.msgId != rootMsgId && slackThreadRoot(msg, byId) == rootMsgId
        }
        return root to replies
    }

    fun extractUrlRanges(text: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        for (match in URL_REGEX.findAll(text)) {
            var end = match.range.last
            while (end >= match.range.first && text[end] in TRAILING_PUNCT) {
                end -= 1
            }
            if (end >= match.range.first) out += match.range.first..end
        }
        return out
    }

    fun firstUrl(text: String): String? {
        val range = extractUrlRanges(text).firstOrNull() ?: return null
        return text.substring(range)
    }

    fun parseMessageInstant(ts: String): Instant? {
        val trimmed = ts.trim()
        if (trimmed.isEmpty()) return null
        slackEpochSeconds(trimmed)?.let { return Instant.ofEpochSecond(it) }
        val normalized = trimmed.replace(' ', 'T')
        return runCatching { Instant.parse(normalized) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse("${normalized}Z") }.getOrNull()
    }

    fun messageClock(ts: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val instant = parseMessageInstant(ts) ?: return ts.take(5)
        val local = instant.atZone(zone)
        return "%02d:%02d".format(Locale.ROOT, local.hour, local.minute)
    }

    fun dayKey(ts: String, zone: ZoneId = ZoneId.systemDefault()): LocalDate? =
        parseMessageInstant(ts)?.atZone(zone)?.toLocalDate()

    fun daySeparatorLabel(date: LocalDate, nowUnix: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val today = Instant.ofEpochSecond(nowUnix).atZone(zone).toLocalDate()
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> if (date.year == today.year) {
                DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US).format(date)
            } else {
                DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US).format(date)
            }
        }
    }

    fun applyReaction(
        reactions: List<ReactionItem>,
        provider: ProviderKind,
        emoji: String,
        remove: Boolean,
    ): List<ReactionItem> {
        val list = reactions.toMutableList()
        if (provider == ProviderKind.Slack) {
            if (remove) {
                val idx = list.indexOfFirst { it.emoji == emoji }
                if (idx >= 0) {
                    val current = list[idx]
                    if (current.count <= 1) list.removeAt(idx)
                    else list[idx] = current.copy(count = current.count - 1, fromMe = false)
                }
                return list
            }
            if (emoji.isEmpty()) return list
            val idx = list.indexOfFirst { it.emoji == emoji }
            if (idx >= 0) {
                val current = list[idx]
                if (!current.fromMe) list[idx] = current.copy(count = current.count + 1, fromMe = true)
            } else {
                list += ReactionItem(emoji = emoji, count = 1, fromMe = true)
            }
            return list
        }
        val iter = list.listIterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (item.fromMe) {
                if (item.count <= 1) iter.remove()
                else iter.set(item.copy(count = item.count - 1, fromMe = false))
            }
        }
        if (remove || emoji.isEmpty()) return list
        val idx = list.indexOfFirst { it.emoji == emoji }
        if (idx >= 0) {
            val current = list[idx]
            list[idx] = current.copy(count = current.count + 1, fromMe = true)
        } else {
            list += ReactionItem(emoji = emoji, count = 1, fromMe = true)
        }
        return list
    }

    private fun slackThreadRoot(msg: MessageItem, byId: Map<String, MessageItem>): String? {
        var current = msg
        val visited = hashSetOf<String>()
        var hops = 0
        while (hops < 32) {
            val parentId = current.replyToId?.takeIf { it.isNotEmpty() } ?: break
            if (parentId == current.msgId) break
            if (!visited.add(current.msgId)) return null
            hops += 1
            val parent = byId[parentId]
            if (parent != null) {
                if (parent.msgId in visited) return null
                current = parent
            } else {
                return parentId
            }
        }
        return if (current.msgId == msg.msgId) null else current.msgId
    }

    private fun quoteLineText(line: String): String? {
        val trimmedStart = line.trimStart()
        return when {
            trimmedStart == ">" -> ""
            line.startsWith("> ") -> line.removePrefix("> ")
            else -> null
        }
    }

    private fun parentSnippet(msg: MessageItem): String {
        val (_, stripped) = splitLeadingReplyQuote(msg.body)
        val source = if (stripped.isBlank()) msg.body else stripped
        val collapsed = source.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (collapsed.isEmpty()) {
            return msg.filename?.trim()?.takeIf { it.isNotEmpty() } ?: "[Media]"
        }
        return collapsed
    }

    private fun truncateQuote(snippet: String): String =
        if (snippet.length <= REPLY_QUOTE_MAX_CHARS) snippet
        else "${snippet.take(REPLY_QUOTE_MAX_CHARS - 1).trimEnd()}…"

    private fun slackEpochSeconds(ts: String): Long? {
        val parts = ts.split('.')
        if (parts.size > 2) return null
        val whole = parts[0]
        if (whole.length !in 10..19 || !whole.all { it.isDigit() }) return null
        if (parts.size == 2 && (parts[1].isEmpty() || !parts[1].all { it.isDigit() })) return null
        return whole.toLongOrNull()
    }
}
