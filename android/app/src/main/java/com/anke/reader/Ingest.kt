package com.anke.reader

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object Ingest {
    internal fun startImport(body: JSONObject?): String {
        val tid = body?.optLong("tid", 0L) ?: 0L
        if (tid <= 0) return "{\"error\":\"缺少 tid\"}"
        val onlyOp = body?.optBoolean("onlyOp", false) ?: false
        val maxPages = body?.optInt("maxPages", 0) ?: 0
        val (task, isNew) = Tasks.startOrGet("import:$tid", "下载帖子 $tid")
        if (!isNew) return JSONObject().put("taskId", task.id).toString()
        Thread {
            try {
                doImport(task, tid, onlyOp, maxPages)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }
    private fun doImport(task: Task, tid: Long, onlyOp: Boolean, maxPages: Int, replace: Book? = null) {
        val client = NgaClient()
        if (!client.configured) throw NgaException("请先在设置里填入 NGA Cookie（ngaPassportUid / ngaPassportCid）")

        // 分段落盘：上次没下完的页还在磁盘上，这次接着下，不从头来
        val saved = Store.readPartial(tid.toString())
        val donePages = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        saved?.donePages?.let { donePages.addAll(it) }
        val collected = java.util.concurrent.ConcurrentHashMap<Long, Floor>()
        saved?.floors?.forEach { collected.putIfAbsent(it.pid, it) }

        task.stage = if (saved == null) "获取第 1 页" else "接着上次下（已有 ${donePages.size} 页）"
        var pages = 1
        var authorId = 0L
        lateinit var first: NgaPage

        try {
            first = client.fetchPage(tid, 1)
            authorId = first.authorId
            pages = if (maxPages > 0) minOf(first.totalPage, maxPages) else first.totalPage
            task.total = pages
            task.current = donePages.size.coerceAtMost(pages)

            // 抓取和渲染分成两段流水线：抓取线程只管拿页（不被渲染拖慢），
            // 渲染在线程池里并行做，中间的页队列有上限，内存不会失控。
            fun stage(page: NgaPage): List<Floor> {
                val fresh = ArrayList<Floor>()
                for (f in page.floors) {
                    if (f.lou < 0) continue
                    if (onlyOp && f.uid != authorId) continue
                    val stored = Books.toStoredFloor(f, authorId, dropSubs = onlyOp)
                    if (collected.putIfAbsent(f.pid, stored) == null) fresh.add(stored)
                }
                return fresh
            }

            // 第 1 页也要落盘，否则断点永远从第 2 页起
            if (donePages.add(1)) Store.appendPartialPage(tid.toString(), 1, stage(first)) else stage(first)

            if (pages > 1) {
                val done = java.util.concurrent.atomic.AtomicInteger(donePages.size)
                val errs = java.util.Collections.synchronizedList(ArrayList<Exception>())
                // 队列里一起带页号：渲染线程落盘时要按页记
                val queue = java.util.concurrent.LinkedBlockingQueue<Pair<Int, NgaPage>>(96)
                val fetching = java.util.concurrent.atomic.AtomicBoolean(true)

                val renderPool = java.util.concurrent.Executors.newFixedThreadPool(RENDER_THREADS)
                repeat(RENDER_THREADS) {
                    renderPool.submit {
                        while (true) {
                            val item = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            if (item != null) {
                                val fresh = stage(item.second)
                                // 每下完一页就追加一段到磁盘：断了也不白下
                                if (donePages.add(item.first)) Store.appendPartialPage(tid.toString(), item.first, fresh)
                            } else if (!fetching.get() && queue.isEmpty()) {
                                return@submit
                            }
                        }
                    }
                }

                val pool = java.util.concurrent.Executors.newFixedThreadPool(CONCURRENCY)
                task.stage = "并发获取 2-$pages 页（$CONCURRENCY 路）"
                for (p in 2..pages) {
                    if (donePages.contains(p)) continue
                    pool.submit {
                        try {
                            Thread.sleep(PAGE_DELAY_MS)
                            val pg = client.fetchPage(tid, p)
                            queue.put(p to pg)
                            val n = done.incrementAndGet()
                            task.current = n
                            task.stage = "已获取 $n/$pages 页"
                        } catch (e: Exception) {
                            // 一页失败就算失败：记下来，并立刻停掉还在排队的页
                            errs.add(e)
                            pool.shutdownNow()
                        }
                    }
                }
                pool.shutdown()
                pool.awaitTermination(60, java.util.concurrent.TimeUnit.MINUTES)
                fetching.set(false)
                renderPool.shutdown()
                renderPool.awaitTermination(30, java.util.concurrent.TimeUnit.MINUTES)
                if (errs.isNotEmpty()) throw errs.first()
            }
        } catch (e: Exception) {
            // 一页都没存下时，把原始原因原样报出来
            if (donePages.isEmpty()) throw e
            val reason = (if (e is NgaException) e.message else e.toString()).orEmpty()
            throw NgaException(
                "下载中断：已保存 ${donePages.size}/$pages 页、${collected.size} 楼" +
                    if (reason.isBlank()) "" else "（$reason）",
            )
        }

        task.stage = "整理楼层"
        val floors = collected.values.sortedBy { it.lou }.toMutableList()
        val cfg = Store.loadConfig()
        val chapters = Books.buildChapters(floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
        val now = Demo.isoNow()
        val book = Book(
            id = tid.toString(), tid = tid,
            title = first.title.ifBlank { "帖子 $tid" },
            author = first.author, authorId = authorId, forum = first.forum, onlyOp = onlyOp,
            source = "nga", pages = pages, maxPages = if (pages < first.totalPage) pages else 0,
            // 重下时保留最初的创建时间；书 id 不变，阅读进度（按 id 存）不受影响
            createdAt = replace?.createdAt ?: now, updatedAt = now,
            floors = floors, chapters = chapters,
        )
        Store.saveBook(book)
        Store.clearPartial(tid.toString())
        task.stage = "完成"
        task.detail = "共 ${floors.size} 楼，${chapters.size} 章"
        task.result = JSONObject().put("id", book.id).put("chapterCount", chapters.size)
            .put("floorCount", floors.size)
        task.done = true
    }
    internal fun startReload(book: Book): String {
        if (book.demo) return "{\"error\":\"演示书不能重下\"}"
        // 重下 = 从头来：续传分片可能来自旧格式（没有 raw），留着会把空白楼层带进新书
        Store.clearPartial(book.tid.toString())
        val (task, isNew) = Tasks.startOrGet("book:${book.id}", "重新下载 ${book.title}")
        if (!isNew) return JSONObject().put("taskId", task.id).toString()
        Thread {
            try {
                doImport(task, book.tid, false, 0, book)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "下载失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }
    internal fun startUpdate(book: Book): String {
        if (book.demo) return "{\"error\":\"演示书不能更新\"}"

        val (task, isNew) = Tasks.startOrGet("book:${book.id}", "更新 ${book.title}")
        if (!isNew) return JSONObject().put("taskId", task.id).toString()
        Thread {
            try {
                doUpdate(task, book)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }
    private fun doUpdate(task: Task, book: Book) {
        val client = NgaClient()
        if (!client.configured) throw NgaException("请先在设置里填入 NGA Cookie")
        // 6 路并发都在往这个集合里加，普通 HashSet 会丢楼甚至死循环
        val known = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            .apply { book.floors.forEach { add(it.pid) } }
        val startPage = book.pages.coerceAtLeast(1)
        task.stage = "检查更新…"
        val first = client.fetchPage(book.tid, startPage)
        val totalPage = first.totalPage
        task.total = totalPage
        task.current = startPage

        // 同样边抓边渲染，原始 BBCode 不留
        val fresh = java.util.concurrent.ConcurrentLinkedQueue<Floor>()
        fun absorb(page: NgaPage) {
            for (f in page.floors) {
                if (f.lou < 0) continue
                // 只看楼主的书：更新也只收楼主，别把评论灌进来
                if (book.onlyOp && f.uid != book.authorId) continue
                if (known.add(f.pid)) fresh.add(Books.toStoredFloor(f, book.authorId, dropSubs = book.onlyOp))
            }
        }
        absorb(first)

        if (totalPage > startPage) {
            val done = java.util.concurrent.atomic.AtomicInteger(startPage)
            val errs = java.util.Collections.synchronizedList(ArrayList<Exception>())
            val pool = java.util.concurrent.Executors.newFixedThreadPool(CONCURRENCY)
            task.stage = "并发获取 $startPage-$totalPage 页（$CONCURRENCY 路）"
            for (p in (startPage + 1)..totalPage) {
                pool.submit {
                    try {
                        Thread.sleep(PAGE_DELAY_MS)
                        absorb(client.fetchPage(book.tid, p))
                        val n = done.incrementAndGet()
                        task.current = n
                        task.stage = "已获取 $n/$totalPage 页"
                    } catch (e: Exception) {
                        errs.add(e)
                        pool.shutdownNow()
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(60, java.util.concurrent.TimeUnit.MINUTES)
            if (errs.isNotEmpty()) throw errs.first()
        }

        val added = fresh.size
        val opAdded = fresh.count { it.isOp }
        Diag.event("update", "id" to book.id, "from" to startPage, "to" to totalPage,
            "added" to added, "opAdded" to opAdded, "author" to book.authorId)
        if (added > 0) {
            val t0 = System.currentTimeMillis()
            // 懒加载出来的 floors 是只读列表：拼一个新列表再排序，不能原地 add/sort
            val merged = (book.floors + fresh).sortedBy { it.lou }.toMutableList()
            val t1 = System.currentTimeMillis()
            val cfg = Store.loadConfig()
            // 新楼都在最后一章之后 → 只重建尾巴；顺序乱了或开着「短楼合并」就退回全量
            val lastLou = book.chapters.lastOrNull()?.lastLou ?: -1
            val pureAppend = fresh.all { it.lou > lastLou }
            book.chapters = if (pureAppend) {
                Books.appendChapters(book.chapters, merged, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
            } else {
                Books.buildChapters(merged, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
            }
            val t2 = System.currentTimeMillis()
            val updated = book.withFloors(merged, totalPage, Demo.isoNow())
            // 新楼都在末尾 → 只 append，不重写整本；否则回退全量保存
            val appendList = fresh.toList()
            val appended = pureAppend && Store.appendFloors(updated, appendList)
            if (!appended) Store.saveBook(updated)
            val t3 = System.currentTimeMillis()
            Diag.event("update-phase", "floors" to merged.size, "mergeMs" to (t1 - t0),
                "chaptersMs" to (t2 - t1), "saveMs" to (t3 - t2))
        }
        task.stage = "完成"
        task.detail = if (added > 0) "新增 $added 楼" else "已是最新"
        task.result = JSONObject().put("id", book.id).put("added", added).put("opAdded", opAdded)
        task.done = true
    }
}
