package accounting.sync

import accounting.model.*
import kotlin.time.Instant

data class OriginalPreview
internal constructor(
    internal val expected: Book,
    internal val expectedLink: LegacyLink,
    val link: LegacyLink,
    val merge: OriginalMerge,
    val queue: OriginalQueue,
) {
    val missingKeys
        get() = link.sources.count { ORIGINAL_KEY !in it.fields }

    val account
        get() = expected.account(requireNotNull(link.original).account)
}

private data class Pull(val rows: List<OriginalRemote>, val link: LegacyLink)

/**
 * A query omits trashed pages. Only a read of the original page under the verified parent with an
 * explicit in_trash flag authorizes a local removal. Never infer one from absence.
 */
private suspend fun Notion.pullOriginal(
    tables: List<OriginalTable>,
    options: OriginalOptions,
    book: Book,
    full: Boolean,
): Pull {
    val start = now()
    val watermarks = options.watermarks.toMutableMap()
    val unreadable = if (full) mutableSetOf() else options.unreadable.toMutableSet()
    val all = mutableListOf<OriginalRemote>()
    // Older snapshots did not retain the sign. Re-read the income table once,
    // without forcing a second full scan of an unrelated large expense table.
    val complete =
        tables
            .filter {
                full || !options.checkedIncomeSigns && it.info.suggested == Direction.INCOME
            }
            .mapTo(mutableSetOf()) { it.source }
    for (table in tables) {
        val since = watermarks[table.source]?.takeUnless { table.source in complete }
        val filter = since?.let {
            timeFilter(
                "last_edited_time",
                "on_or_after",
                Instant.fromEpochMilliseconds(it - 120_000).toString(),
            )
        }
        val rows = pages(table.source, table.details, filter).map { table.read(it) }
        val newest = rows.maxOfOrNull { Instant.parse(it.raw.edited).toEpochMilliseconds() }
        if (newest != null) watermarks[table.source] = maxOf(since ?: 0, newest)
        all.addAll(rows)
        if (unreadable.isNotEmpty()) rows.forEach { unreadable.remove(it.raw.page) }
    }
    // A just-reviewed exception may be years older than the incremental watermark.
    if (
        complete.isNotEmpty() ||
            book.documents.values.any {
                it.original == null && (it.current.item as? Entry)?.legacyPage != null
            }
    ) {
        val available = tables.associateBy { it.source }
        val seen = all.mapTo(mutableSetOf()) { it.raw.page }
        suspend fun verifyMissing(table: OriginalTable, page: String) {
            if (!seen.add(page)) return
            try {
                all.add(readOriginal(table, page))
                unreadable.remove(page)
            } catch (e: UnreadableOriginalPage) {
                unreadable.add(e.page)
            }
        }
        for ((page, doc) in OriginalIndex(book).pages) {
            if (page in seen || doc.original?.base?.removed == true) continue
            if (doc.original != null && doc.original.source !in complete) continue
            val raw = book.documents["legacy:$page"]?.effective as? Legacy
            val source = doc.original?.source ?: raw?.source ?: continue
            val table = available[source] ?: continue
            val entry = doc.current.item as Entry
            if (doc.original == null) {
                val direction = requireNotNull(table.info.suggested)
                if (!entry.isPostedCny(book)) continue
                if (
                    entry.direction != direction &&
                        entry.direction != raw?.postingDirection(direction)
                )
                    continue
            }
            verifyMissing(table, page)
        }
        if (complete.isNotEmpty())
            for (raw in book.legacy) {
                if (raw.source !in complete || raw.page in seen) continue
                val table = available[raw.source] ?: continue
                verifyMissing(table, raw.page)
            }
    }
    val updated =
        options.copy(
            watermarks = watermarks,
            lastFull = if (full) start else options.lastFull,
            unreadable = unreadable,
            checkedIncomeSigns =
                options.checkedIncomeSigns || tables.any { it.info.suggested == Direction.INCOME },
        )
    return Pull(all, tables.legacyLink(updated))
}

/** GETs and safe query POSTs only. The preview is an immutable, uncommitted candidate. */
suspend fun Notion.previewOriginal(
    book: Book,
    saved: LegacyLink,
    account: String,
    selected: List<LegacySource> = saved.sources,
): OriginalPreview {
    require(saved.original == null && selected.isNotEmpty()) { "原库连接已变更，请重新检查" }
    require(book.activeAccounts.any { it.currency == "CNY" && it.id == account }) { "请选择可用的人民币账户" }
    val tables = selected.map { originalTable(it) }
    val targets = tables.flatMap { it.targets.entries }.associate { it.key to it.value }
    require(targets.values.none { id -> tables.any { it.source == id } }) { "周月总结不能指向明细库" }
    targets.values.distinct().forEach { summaryFields(it) }
    val options =
        OriginalOptions(
            account,
            targets,
            otherSources =
                saved.sources.filterNot { old -> tables.any { it.source == old.source } },
        )
    tables.legacyLink(options).routes()
    val pull = pullOriginal(tables, options, book, true)
    val merge = book.mergeOriginal(pull.link, pull.rows, initial = true)
    return OriginalPreview(book, saved, pull.link, merge, merge.book.originalQueue(pull.link))
}

private fun List<OriginalTable>.verifyAgainst(link: LegacyLink) {
    require(
        map { it.info.source } == link.sources.map { it.source } &&
            flatMap { it.targets.entries }.associate { it.key to it.value } ==
                link.original?.summaries
    ) {
        "周月关联目标已改变，已暂停写入，请重新预览"
    }
    for ((table, expected) in zip(link.sources)) {
        require(expected.fields == table.fields.ids && table.info.suggested == expected.suggested) {
            "明细库字段已变更，请重新预览"
        }
    }
}

internal suspend fun Notion.activateOriginal(preview: OriginalPreview): LegacyLink {
    val checked = preview.link.sources.map { originalTable(it) }
    checked.verifyAgainst(preview.link)
    val tables = checked.map {
        if (ORIGINAL_KEY in it.fields.ids) it else originalTable(it.info, addKey = true)
    }
    val link = tables.legacyLink(requireNotNull(preview.link.original))
    require(
        tables.flatMap { it.targets.entries }.associate { it.key to it.value } ==
            link.original?.summaries
    ) {
        "周月关联已变化，请重新检查"
    }
    return link
}

/** Run one writer per session. Local saves can continue during every HTTP request. */
internal class OriginalSynchronizer(
    private val api: Notion,
    private val storage: SyncStorage,
    private val progress: (String) -> Unit = {},
) {
    suspend fun sync(active: LegacyLink, forceFull: Boolean = false): LegacyLink {
        val options = requireNotNull(active.original)
        val full = forceFull || now() - options.lastFull !in 0 until 86_400_000L
        val before = storage.apply { it }
        val bookId = before.settings.bookId
        progress("正在核对原库字段")
        val tables = active.sources.map { api.originalTable(it) }
        tables.verifyAgainst(active)
        require(tables.all { ORIGINAL_KEY in it.fields.ids }) { "请重新启用原库同步" }
        val pull = api.pullOriginal(tables, options, before, full)
        val link = pull.link
        val byDirection = tables.associateBy { it.info.suggested }
        val byId = tables.associateBy { it.source }
        val merged = storage.apply {
            require(it.settings.bookId == bookId) { "账本已切换，请重新检查" }
            it.mergeOriginal(link, pull.rows).book
        }
        val queue = merged.originalQueue(link)
        val next = requireNotNull(link.original)
        val unreadable = next.unreadable.toMutableSet()
        val writes = queue.uncertain + queue.create + queue.revise + queue.trash
        for ((i, expected) in writes.withIndex()) {
            progress("同步原库 · ${i+1} / ${writes.size}")
            val table =
                expected.original?.let { byId.getValue(it.source) }
                    ?: byDirection.getValue((expected.current.item as Entry).direction)
            try {
                write(link, table, expected)
            } catch (e: UnreadableOriginalPage) {
                unreadable.add(e.page)
            }
        }
        val pending = storage.apply { it }.originalQueue(link).relations
        val relations = OriginalRelations(api, storage, link)
        var problem: IllegalArgumentException? = null
        for ((i, doc) in pending.withIndex()) {
            if (doc.original?.page in unreadable) continue
            progress("核对周月关联 · ${i+1} / ${pending.size}")
            try {
                relations.attach(byId.getValue(requireNotNull(doc.original).source), doc)
            } catch (e: UnreadableOriginalPage) {
                unreadable.add(e.page)
            } catch (e: IllegalArgumentException) {
                // A formula may not have recalculated yet. Do not block unrelated links.
                if (problem == null) problem = e
            }
        }
        problem?.let { throw it }
        return link.copy(original = next.copy(lastSync = now(), unreadable = unreadable))
    }

    private suspend fun merge(link: LegacyLink, row: OriginalRemote) = storage.apply {
        it.mergeOriginal(link, listOf(row)).book
    }

    private suspend fun write(link: LegacyLink, table: OriginalTable, expected: Document) {
        if (storage.apply { it }.documents[expected.id] != expected) return
        val row = expected.current.item as Entry
        val prior =
            expected.original
                ?: OriginalState(
                    table.source,
                    key = row.originalKey(),
                    sourceDirection = table.info.suggested,
                )
        val page = prior.page
        if (page == null) {
            val found = api.lookupOriginal(table, prior.key)
            if (found != null) {
                merge(link, found)
                return
            }
            if (prior.uncertain || expected.current.removed) return
            val desired = expected.originalValue()
            val properties = table.properties(desired, createKey = prior.key)
            val marked = prior.copy(sent = desired)
            if (!storage.markOriginal(expected, marked)) return
            val created =
                try {
                    api.addOriginalPage(table.source, properties)
                } catch (e: ConnectionError) {
                    if (e.definite && e.code != 409)
                        storage.transitionOriginal(expected.id, marked, prior)
                    throw e
                }
            // Persist the page ID even if the read-back is interrupted.
            storage.transitionOriginal(expected.id, marked, marked.copy(page = created))
            merge(link, api.readOriginal(table, created))
            return
        }

        // Restoring a trashed page must precede editing its properties. Read back between steps.
        repeat(2) {
            val remote = api.readOriginal(table, page)
            val doc = merge(link, remote).documents.getValue(expected.id)
            val state = requireNotNull(doc.original)
            val wanted = doc.originalValue()
            if (state.conflict != null || state.base == wanted || doc.current != expected.current)
                return
            require(
                state.page == page && state.source == table.source && state.base == remote.value
            ) {
                "原页内容发生变化，请重新核对"
            }
            val trash = wanted.removed.takeIf { it != remote.removed }
            val value = if (trash == false) remote.value.copy(removed = false) else wanted
            val props = if (trash == null) table.properties(wanted, remote) else null
            if (!storage.markOriginal(doc, state.copy(sent = value))) return
            api.updateOriginalPage(table.source, page, props, trash)
            val actual = api.readOriginal(table, page)
            val saved = merge(link, actual).documents.getValue(doc.id)
            if (saved.original?.conflict != null) return
            require(actual.value == value || trash == true && actual.removed) {
                "原库尚未返回提交的内容，请稍后同步"
            }
            if (trash != false || wanted == value) return
        }
    }
}

internal suspend fun SyncStorage.markOriginal(expected: Document, next: OriginalState): Boolean {
    val marked = expected.copy(original = next)
    return apply { book ->
            if (book.documents[expected.id] != expected) book else book.replace(marked)
        }
        .documents[expected.id] == marked
}

internal suspend fun SyncStorage.transitionOriginal(
    id: String,
    expected: OriginalState,
    next: OriginalState,
) {
    apply { book ->
        val doc = book.documents.getValue(id)
        require(doc.original == expected) { "关联已变更，请重新核对" }
        book.replace(doc.copy(original = next))
    }
}
