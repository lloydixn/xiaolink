package wtf.mahdi.glassesconnect.protocol

/**
 * SystemProtos.SystemSetting: read with System id 14 (f34 Request {items bitmask}), reply and write (id 15) carry System f35.
 * Value meanings from the official settings UI (MiWearSettingFragment, GestureSettingFragment, *DialogKt).
 * Numbers without labels (gestures, wear, eye tracking, ...) are never set by the official app; meanings unknown.
 * Edits are applied to the raw bytes read from the glasses, so unknown fields survive a write.
 */
object GlassesSettings {
    sealed interface Kind
    data object Bool : Kind
    data class Number(val min: Long = 0, val max: Long = 255) : Kind
    data class Choice(val options: Map<Long, String>) : Kind

    /** [path] is relative to the group message; [signed] marks int32 fields. */
    data class Item(val path: List<Int>, val label: String, val kind: Kind, val signed: Boolean = false)
    data class Group(val field: Int, val bit: Int, val title: String, val items: List<Item>)

    const val SYSTEM_FIELD = 35
    /** 0 = unsupported (official app hides the item), 1 = on, 2 = off. */
    private val onOff = Choice(mapOf(1L to "On", 2L to "Off"))

    val groups: List<Group> = listOf(
        Group(5, 16, "指示灯", listOf(
            Item(listOf(1), "亮度", Choice(mapOf(4L to "更低", 1L to "低", 2L to "中", 3L to "高"))),
            Item(listOf(2), "支持更低档位 (只读)", Number()),
            Item(listOf(3), "充电指示灯", onOff, signed = true),
        )),
        Group(6, 32, "AI 助手", listOf(
            Item(listOf(1), "语音唤醒", Bool),
            Item(listOf(2), "相机访问", Bool),
            Item(listOf(3), "协同唤醒", Bool),
            Item(listOf(4), "支持的音色 (只读；3 = 两者)", Number()),
            Item(listOf(5), "语音音色", Choice(mapOf(1L to "砂糖", 2L to "柚子"))),
            Item(listOf(6), "眼球追踪", Number(-1, 255), signed = true),
        )),
        Group(7, 64, "媒体", listOf(
            Item(listOf(1), "拍摄模式", Choice(mapOf(1L to "点按拍照 / 长按录像", 2L to "点按录像 / 长按拍照"))),
            Item(listOf(2), "视频时长", Choice((listOf(15L, 60L, 120L, 180L, 300L, 600L).associateWith { "${it}s" } + listOf(1200L, 1800L, 2400L).associateWith { "${it}s (override)" }))),
            Item(listOf(3), "自动同步（官方 App 始终发送关闭）", Bool),
            Item(listOf(4), "麦克风收音", Choice(mapOf(1L to "全向", 2L to "向前"))),
            Item(listOf(5), "过热保护", Choice(mapOf(1L to "On", 2L to "关闭 (有风险)"))),
            Item(listOf(6), "防护提醒", onOff),
            Item(listOf(7), "提示音量", Choice(mapOf(1L to "自动", 2L to "高", 3L to "中", 4L to "低"))),
            Item(listOf(8), "录制手势", Choice(mapOf(1L to "双指轻点", 2L to "双指长按", 3L to "无"))),
            Item(listOf(9), "手表预览", Number()),
            Item(listOf(10), "实况照片", Number()),
            Item(listOf(11), "画幅 / 画质", Number()),
            Item(listOf(12), "慢动作时长", Number(0, 3600)),
            Item(listOf(13), "运动延迟时长", Number(0, 3600)),
        )),
        Group(8, 128, "耳机", listOf(
            Item(listOf(1), "佩戴检测", Bool),
            Item(listOf(2), "自适应音量", Bool),
            Item(listOf(3), "防漏音", Bool),
            Item(listOf(4), "音乐控制", Choice(mapOf(1L to "单击", 2L to "双击"))),
            Item(listOf(5), "音效", Number()),
        )),
        Group(9, 256, "OTA", listOf(
            Item(listOf(1), "静默更新", Bool),
            Item(listOf(2, 1), "自动下载", Bool),
            Item(listOf(2, 2), "自动升级", Bool),
        )),
        Group(10, 512, "手势", listOf(
            Item(listOf(1, 1), "触控板：单击", Number()),
            Item(listOf(1, 2), "触控板：双击", Number()),
            Item(listOf(1, 3), "触控板：三击", Number()),
            Item(listOf(1, 4), "触控板：长按", Number()),
            Item(listOf(1, 5), "触控板：后→前滑动", Number()),
            Item(listOf(1, 6), "触控板：前→后滑动", Number()),
            Item(listOf(1, 7), "触控板：双指轻点", Number()),
            Item(listOf(1, 8), "触控板：双指长按", Number()),
            Item(listOf(2, 1), "按键：短按", Number()),
            Item(listOf(2, 2), "按键：长按", Number()),
        )),
        Group(1, 1, "通知", listOf(
            Item(listOf(1), "自动亮屏", Number(-1, 255), signed = true),
            Item(listOf(2), "仅锁屏时", Number(-1, 255), signed = true),
            Item(listOf(3), "仅佩戴时", Number(-1, 255), signed = true),
            Item(listOf(4), "手腕放下", Number(-1, 255), signed = true),
        )),
        Group(2, 2, "勿扰模式", listOf(Item(listOf(1), "与手机同步", Bool))),
        Group(3, 4, "佩戴", listOf(
            Item(listOf(1), "佩戴模式", Number(-1, 255), signed = true),
            Item(listOf(2, 1), "功耗模式", Number(-1, 255), signed = true),
        )),
        Group(4, 8, "断连提醒", listOf(Item(listOf(1), "提醒", Bool))),
    )

    val allBits = groups.sumOf { it.bit }

    fun request(bits: Int = allBits): ByteArray = GlassesCommands.system(14, Proto.encode { message(34) { uint(1, bits) } })

    /** Write sends one group only, like the official SetMediaSetting (only mediaSetting is set). */
    fun write(group: Group, setting: ByteArray): ByteArray {
        val sub = Proto.bytes(Proto.decode(setting), group.field) ?: byteArrayOf()
        return GlassesCommands.system(15, Proto.encode { message(SYSTEM_FIELD) { bytes(group.field, sub) } })
    }

    /** SystemSetting bytes from a type 2 / id 14 reply, else null. */
    fun parse(packet: ByteArray): ByteArray? = runCatching {
        val envelope = Proto.decode(packet)
        if (Proto.scalar(envelope, 1) != 2L || Proto.scalar(envelope, 2) != 14L) return null
        Proto.bytes(Proto.decode(Proto.bytes(envelope, 4) ?: return null), SYSTEM_FIELD)
    }.getOrNull()

    fun get(setting: ByteArray, group: Group, item: Item): Long? {
        var fields = Proto.decode(setting)
        val path = listOf(group.field) + item.path
        for (n in path.dropLast(1)) fields = Proto.decode(Proto.bytes(fields, n) ?: return null)
        val raw = Proto.scalar(fields, path.last()) ?: return null
        return if (item.signed) raw.toInt().toLong() else raw
    }

    fun set(setting: ByteArray, group: Group, item: Item, value: Long): ByteArray =
        setPath(setting, listOf(group.field) + item.path, value)

    private fun setPath(message: ByteArray, path: List<Int>, value: Long): ByteArray {
        val fields = Proto.decode(message)
        val n = path.first()
        val replacement = if (path.size == 1) Proto.Field(n, 0, value)
            else Proto.Field(n, 2, data = setPath(Proto.bytes(fields, n) ?: byteArrayOf(), path.drop(1), value))
        val index = fields.indexOfLast { it.number == n }
        val updated = if (index < 0) fields + replacement
            else fields.filterIndexed { i, f -> f.number != n || i == index }.map { if (it.number == n) replacement else it }
        return Proto.encode { updated.forEach { field(it) } }
    }
}
