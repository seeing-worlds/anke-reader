package com.anke.reader

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** 演示安科：不用 Cookie 也能先看排版。内容覆盖标题、骰点、引用、折叠、彩色字、表情、列表、代码块、楼中楼。 */
object Demo {

    private const val OP_UID = 30217741L
    private const val OP_NAME = "地铁末班车"

    private fun ts(day: Int, hour: Int, minute: Int): Long {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        f.timeZone = TimeZone.getTimeZone("GMT+8")
        return (f.parse(String.format(Locale.US, "2026-01-%02d %02d:%02d", day, hour, minute))?.time ?: 0L) / 1000
    }

    private fun f(
        lou: Int,
        uid: Long,
        name: String,
        time: Long,
        raw: String,
        likes: Int = 0,
        subs: List<NgaRawSub> = emptyList(),
    ) = NgaRawFloor(pid = 10_000_000L + lou * 137L, lou = lou, uid = uid, name = name,
        ts = time, likes = likes, raw = raw, subs = subs)

    private fun sub(pid: Long, uid: Long, name: String, time: Long, raw: String) =
        NgaRawSub(pid, uid, name, time, raw)

    private val A = 44002211L to "速通型读者"
    private val B = 51120033L to "只会说好耶"
    private val C = 18220401L to "深夜吐槽机"
    private val D = 62210987L to "骰运检定员"
    private val E = 77334455L to "潜水艇上浮"
    private val F = 30455812L to "逻辑扭曲者"

    fun build(): Book {
        val floors = ArrayList<NgaRawFloor>()

        floors.add(f(0, OP_UID, OP_NAME, ts(12, 20, 30), """
【序章 · 末班地铁】

你在末班地铁的最后一节车厢里醒来。手机没电，窗外是不认识的站名。

座位的另一端放着一本没有封皮的书。翻开第一页，上面写着你的名字，和一个你不记得的日期。

<div class='dice'><b>ROLL : 1d100</b>=12+36=<b>48</b></div>

[quote]规则很简单：
每层更新至少推进一次选择；
遇到骰点会公开过程；
读者可以在楼里投票，票数最高的选项优先。[/quote]

[collapse=点击查看世界观设定]
你所在的城市叫「灰港」，一条环形地铁线在夜里会多出一站。站名叫[color=orange]雾钟站[/color]，只有末班车停靠。车厢里的乘客，都是被这一站选中的人。
[/collapse]

[quote][b]Reply to [pid=10000137,1,1]Reply[/pid] Post by [uid=44002211]速通型读者[/uid](2026-01-12 20:31)[/b][/quote]

那么，你的第一个动作是？

1. 翻到书的第二页
2. 起身走向驾驶室
3. 把书放回座位，继续睡
""".trimIndent(), likes = 37, subs = listOf(
            sub(20_000_001, B.first, B.second, ts(12, 20, 33), "我提名 2！驾驶室永远有惊喜"),
            sub(20_000_002, D.first, D.second, ts(12, 20, 34), "[s:ac:goodjob] 蹲一个长更，别断更啊"),
        )))

        floors.add(f(1, A.first, A.second, ts(12, 20, 31), "第一层就开坑，蹲一个。这种开局我熟，后面八成要出事。", 12))
        floors.add(f(2, D.first, D.second, ts(12, 20, 34), "骰点先来个 1d100 定个基调。[s:ac:goodjob]", 5))
        floors.add(f(3, C.first, C.second, ts(12, 20, 36),
            "[quote]1. 翻到书的第二页[/quote]这选项看起来最安全，但安科里最安全的选项往往是陷阱。我选 2。", 21))

        floors.add(f(4, OP_UID, OP_NAME, ts(12, 21, 5), """
【第一章 · 雾钟站】

骰点结果：[b]48[/b]，中性偏保守。

你把书合上，起身走向驾驶室。车厢连接处的门是开着的，风从那里灌进来，带着铁锈和雨的味道。

驾驶室空着。操纵台上放着一个老式铜制车钟，指针停在[color=skyblue]十二点零七分[/color]。

<div class='dice'><b>ROLL : 1d100</b>=71+9=<b>80</b></div>

车钟的指针突然跳了一下。

1. 敲响车钟
2. 把指针拨回十二点
3. 退回车厢
""".trimIndent(), likes = 58, subs = listOf(
            sub(20_000_003, F.first, F.second, ts(12, 21, 9), "敲钟！这不敲等着干嘛"),
            sub(20_000_004, A.first, A.second, ts(12, 21, 11), "按安科定律，敲钟=开门=进新地图，节奏太顺反而可疑"),
        )))

        floors.add(f(5, F.first, F.second, ts(12, 21, 9), "敲钟！这不敲等着干嘛。", 9))
        floors.add(f(6, B.first, B.second, ts(12, 21, 10), "[s:ac:blink] 好耶，终于要动了", 3))
        floors.add(f(7, E.first, E.second, ts(12, 21, 12), "80 是个好骰点，稳了。", 7))

        floors.add(f(8, OP_UID, OP_NAME, ts(12, 22, 40), """
【第二章 · 钟声】

你敲响了车钟。

声音不是从铜钟里出来的，是从车厢里每一个人的胸腔里出来的。所有人同时抬头。

<div class='dice'><b>ROLL : 1d100</b>=23+41=<b>64</b></div>

车速没有变化，但窗外的站名变了：

[list]
[*]雾钟站
[*]雾钟站
[*]雾钟站
[/list]

[color=crimson]你意识到：车在同一个站停下来了很多次，而你从没感觉到停过。[/color]

[collapse=车钟铭文]
雾起时，勿信钟声；钟响时，勿信车窗。
[/collapse]

1. 拉下紧急制动
2. 走向书所在的车厢
3. 询问对面座位上的老人
""".trimIndent(), likes = 66, subs = listOf(
            sub(20_000_005, C.first, C.second, ts(12, 22, 44), "纯纯的恐怖片开局，第 3 项一定没好事"),
            sub(20_000_006, D.first, D.second, ts(12, 22, 47), "[s:ac:偷笑] 我赌五毛，老人是上一轮的乘客"),
        )))

        floors.add(f(9, C.first, C.second, ts(12, 22, 44), "纯纯的恐怖片开局，第 3 项一定没好事。", 11))
        floors.add(f(10, D.first, D.second, ts(12, 22, 47), "[s:ac:偷笑] 我赌五毛，老人是上一轮的乘客。", 8))

        floors.add(f(11, OP_UID, OP_NAME, ts(12, 23, 55), """
【第三章 · 对面的人】

你走向对面的老人。

他穿着一件很旧的深色外套，膝上放着另一本书——和你手里的那本一模一样，只是封面还在。

<div class='dice'><b>ROLL : 1d100</b>=88+2=<b>90</b></div>

他先开口了：「你翻到第几页了？」

1. 谎报页数
2. 老实回答
3. 反问他的页数
""".trimIndent(), likes = 44, subs = listOf(
            sub(20_000_007, A.first, A.second, ts(12, 23, 58), "90 大成功，直接老实回答吧"),
            sub(20_000_008, F.first, F.second, ts(13, 0, 3), "谎报！谎报才是活着的关键"),
        )))

        floors.add(f(12, A.first, A.second, ts(12, 23, 58), "90 大成功，直接老实回答吧。", 6))
        floors.add(f(13, F.first, F.second, ts(13, 0, 3), "谎报！谎报才是活着的关键。", 10))
        floors.add(f(14, E.first, E.second, ts(13, 0, 6),
            "[quote]他先开口了：「你翻到第几页了？」[/quote]这句话细思极恐，他怎么知道是书的问题。", 15))

        floors.add(f(15, OP_UID, OP_NAME, ts(13, 0, 20), """
【第四章 · 页数】

你老实回答了。

老人笑了一下，把他的书合上：「我翻到第四十页，用了十一年。」

[code]
第 1 页：登车
第 2 页：敲钟
第 3 页：对话
……
第 40 页：下车
[/code]

他指了指你手里的书：[color=seagreen]「你的第一页，是我写的。」[/color]

1. 把书扔出窗外
2. 请他继续写
3. 撕掉第一页
""".trimIndent(), likes = 83, subs = listOf(
            sub(20_000_009, B.first, B.second, ts(13, 0, 24), "[s:ac:惊] 这个转折我没想到"),
            sub(20_000_010, C.first, C.second, ts(13, 0, 26), "撕掉第一页！篡改存档！"),
        )))

        floors.add(f(16, B.first, B.second, ts(13, 0, 24), "[s:ac:惊] 这个转折我没想到。", 4))
        floors.add(f(17, C.first, C.second, ts(13, 0, 26), "撕掉第一页！篡改存档！", 13))

        val stored = floors.map { Books.toStoredFloor(it, OP_UID) }.toMutableList()
        val cfg = Store.loadConfig()
        val chapters = Books.buildChapters(stored, false, cfg.minChapterChars).toMutableList()
        val now = isoNow()
        return Book(
            id = "demo", tid = 0, title = "末班地铁（演示安科）", author = OP_NAME,
            authorId = OP_UID, forum = "安科", source = "demo", pages = 0,
            createdAt = now, updatedAt = now, floors = stored, chapters = chapters,
        )
    }

    fun isoNow(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date())
    }

    /** 只允许首次启动塞演示书；用户把书全删了之后不该下次启动又冒出来。 */
    private fun seedMarker() = java.io.File(Store.rootDir, "demo.seeded")

    /** 书架为空时写入演示书（首次启动）。 */
    fun seedIfEmpty() {
        val marker = seedMarker()
        if (Store.listMetas().isNotEmpty()) {
            // 老用户已有书架：补记「已经给过演示书」，以后删空也不复活。
            if (!marker.exists()) runCatching { marker.writeText("1") }
            return
        }
        if (marker.exists()) return
        val book = build()
        Store.saveBook(book)
        runCatching { marker.writeText("1") }
    }
}
