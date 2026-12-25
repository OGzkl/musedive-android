package gg.neighbor.musedive.core.command

class TransientMessages {
    private data class Notice(val pkg: String, val text: String, val time: Long)
    private val queue = ArrayDeque<Notice>()
    private val sensitive = Regex("""(?i)otp|passcode|password|verification code|验证码|校验码|动态码|密码|(?:\p{Nd}[ -]?){4}""")

    @Synchronized fun add(pkg: String, raw: String, now: Long) {
        if (raw.length !in 1..160 || sensitive.containsMatchIn(raw)) return
        val text = raw.replace('\n', ' ').replace('\r', ' ').trim()
        if (text.isEmpty()) return
        queue.removeAll { it.pkg != pkg || it.text == text || now - it.time !in 0L until 5000L }
        if (queue.size >= 5) queue.removeFirst()
        queue.addLast(Notice(pkg, text, now))
    }

    @Synchronized fun read(pkg: String, now: Long): List<String> {
        queue.removeAll { now - it.time !in 0L until 5000L }
        return queue.filter { it.pkg == pkg }.map {
            val ticks = (now - it.time) / 100
            "${it.text} (-${ticks / 10}.${ticks % 10}s)"
        }
    }

    @Synchronized fun clear() = queue.clear()
}
