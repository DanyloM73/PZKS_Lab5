package com.danylom73.pipeline

import java.util.PriorityQueue

data class Schedule(
    val order: List<Int>,
    val makespan: Int,
    val optimal: Boolean,
    val exploredStates: Int,
    val greedyMakespan: Int,
    val lowerBound: Int = makespan,
)

class DynamicPipelineScheduler(
    private val graph: TaskGraph,
    private val config: PipelineConfig,
    private val stateLimit: Int = DEFAULT_STATE_LIMIT,
) {
    private val n = graph.size
    private val layers = config.layers
    private val all = if (n >= 64) -1L else (1L shl n) - 1
    private val duration = IntArray(n) { graph.tasks[it].duration }
    private val operands = Array(n) { graph.tasks[it].operands.toIntArray() }
    private val operandMask = LongArray(n) { index -> operands[index].fold(0L) { mask, operand -> mask or (1L shl operand) } }
    private val consumerMask = LongArray(n) { index -> graph.consumers[index].fold(0L) { mask, consumer -> mask or (1L shl consumer) } }
    private val simulator = PipelineSimulator(graph, config)
    private val write = PipelineConfig.MEMORY_ACCESS_TIME

    private val chainTime = IntArray(n).also { chain ->
        for ((index, _, _, duration) in graph.tasks.sortedByDescending(Task::level)) {
            val tail = graph.consumers[index].maxOfOrNull { 2 + chain[it] } ?: 0
            chain[index] = layers * duration + tail
        }
    }

    private val tailTime = IntArray(n) { chainTime[it] - duration[it] + write }

    private val byTail = (0 until n).sortedByDescending { tailTime[it] }.toIntArray()

    private val twins = LongArray(n) { task ->
        (0 until n).filter { other ->
            other != task && duration[other] == duration[task] &&
                graph.consumers[task].isNotEmpty() && graph.consumers[other] == graph.consumers[task]
        }.fold(0L) { mask, other -> mask or (1L shl other) }
    }

    init {
        check(write == 1) { "Пошук розрахований на читання й запис тривалістю 1." }
    }

    fun schedule(): Schedule {
        if (n == 0) return Schedule(emptyList(), 0, true, 0, 0)
        val path = graph.criticalPath
        val strategies = listOf<Comparator<Move>>(
            compareBy({ it.stall }, { -path[it.task] }, { it.task }),
            compareBy({ -path[it.task] }, { it.stall }, { it.task }),
            compareBy({ it.cost }, { -path[it.task] }, { it.task }),
            compareBy({ -tailTime[it.task] }, { it.stall }, { it.task }),
            compareBy({ it.stall }, { duration[it.task] }, { -path[it.task] }, { it.task }),
            compareBy({ it.stall }, { -duration[it.task] }, { -path[it.task] }, { it.task }),
        )
        val greedy = strategies.map(::greedy)
            .map { it to simulator.run(it) }
            .minWith(compareBy({ it.second.makespan }, { it.second.blockedTime }))
            .let { (order, run) -> order to run.makespan }

        if (n > MAX_SEARCH_TASKS) return Schedule(greedy.first, greedy.second, false, 0, greedy.second, lowerBound = 0)
        val found = search(greedy.second)
        return when {
            found == null -> Schedule(greedy.first, greedy.second, false, explored, greedy.second, lowerBound = abortBound)
            found.first.isEmpty() -> Schedule(greedy.first, greedy.second, true, explored, greedy.second)
            else -> {
                val makespan = simulator.run(found.first).makespan
                check(makespan == found.second) { "Розбіжність пошуку (${found.second}) і моделі ($makespan)" }
                Schedule(found.first, makespan, true, explored, greedy.second)
            }
        }
    }

    private class Key(val admitted: Long, val data: IntArray) {
        private val hash = 31 * admitted.hashCode() + data.contentHashCode()

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean =
            other is Key && admitted == other.admitted && data.contentEquals(other.data)
    }

    private class Move(val task: Int, val stall: Int, val cost: Int, val next: Key, val goal: Boolean)

    private val start = Key(0L, IntArray(layers))

    private fun busyCount(key: Key) = key.data[layers - 1]

    private fun busyStart(key: Key, index: Int) = key.data[layers + 2 * index] - 1

    private fun busyEnd(key: Key, index: Int) = key.data[layers + 2 * index + 1]

    private fun pendingBase(key: Key) = layers + 2 * busyCount(key)

    private fun pendingCount(key: Key) = key.data.size - pendingBase(key)

    private fun pendingTask(key: Key, index: Int): Int = key.data[pendingBase(key) + index] / OFFSET_RANGE

    private fun pendingExit(key: Key, index: Int): Int = key.data[pendingBase(key) + index] % OFFSET_RANGE - 2

    private fun moves(key: Key): List<Move> {
        val result = ArrayList<Move>()
        val pending = pendingCount(key)
        var tried = 0L
        val stallOf = IntArray(n)
        for (task in 0 until n) {
            if (key.admitted and (1L shl task) != 0L || operandMask[task] and key.admitted != operandMask[task]) continue
            var entry = if (key.admitted == 0L) write else 0
            for (index in 0 until pending) {
                val owner = pendingTask(key, index)
                if (owner < n && operandMask[task] and (1L shl owner) != 0L) entry = maxOf(entry, pendingExit(key, index) + 2)
            }
            var moved = true
            while (moved) {
                moved = false
                for (index in 0 until busyCount(key)) {
                    if (busyStart(key, index) < entry && entry < busyEnd(key, index)) {
                        entry = busyEnd(key, index)
                        moved = true
                    }
                }
                if (config.singleChannel && (0 until pending).any { pendingExit(key, it) == entry - 1 }) {
                    entry++
                    moved = true
                }
            }
            var twin = twins[task] and tried
            var symmetric = false
            while (twin != 0L && !symmetric) {
                symmetric = stallOf[java.lang.Long.numberOfTrailingZeros(twin)] == entry
                twin = twin and (twin - 1)
            }
            if (symmetric) continue
            tried = tried or (1L shl task)
            stallOf[task] = entry
            result += advance(key, task, entry)
        }
        return result
    }

    private fun advance(key: Key, task: Int, entry: Int): Move {
        val enter = IntArray(layers)
        val depart = IntArray(layers)
        enter[0] = entry
        for (layer in 0 until layers) {
            val finish = enter[layer] + duration[task]
            depart[layer] = if (layer < layers - 1) maxOf(finish, key.data[layer]) else finish
            if (layer < layers - 1) enter[layer + 1] = depart[layer]
        }
        val now = depart[0]
        val exit = depart[layers - 1]
        val admitted = key.admitted or (1L shl task)
        if (admitted == all) return Move(task, entry, exit + write, Key(all, IntArray(0)), true)

        val data = ArrayList<Int>(layers - 1 + pendingCount(key) + 1)
        for (layer in 1 until layers) data += depart[layer] - now
        val busy = ArrayList<Long>()
        for (index in 0 until busyCount(key)) {
            val end = busyEnd(key, index) - now
            if (end > 0) busy += interval(maxOf(busyStart(key, index) - now, -1), end)
        }
        for (layer in 1 until layers) busy += interval(enter[layer] - now, depart[layer] - now)
        busy.sort()
        data += busy.size
        for (packed in busy) {
            data += (packed shr 32).toInt() + 1
            data += packed.toInt()
        }
        val entries = ArrayList<Int>()
        fun keep(owner: Int, exitAt: Int) {
            val offset = exitAt - now
            if (offset < -2) return
            val code = when {
                owner != ANY && consumerMask[owner] and admitted.inv() != 0L -> owner
                config.singleChannel -> ANY
                else -> return
            }
            entries += code * OFFSET_RANGE + offset + 2
        }
        for (index in 0 until pendingCount(key)) keep(pendingTask(key, index), pendingExit(key, index))
        keep(task, exit)
        entries.sort()
        data += entries
        return Move(task, entry, now, Key(admitted, data.toIntArray()), false)
    }


    private fun interval(start: Int, end: Int): Long = (start.toLong() shl 32) or end.toLong()

    private fun greedy(order: Comparator<Move>): List<Int> {
        var key = start
        val result = mutableListOf<Int>()
        while (key.admitted != all) {
            val move = moves(key).minWith(order)
            result += move.task
            key = move.next
        }
        return result
    }

    private class Info(val cost: Int, val parent: Key?, val task: Int)

    private class Entry(val estimate: Int, val cost: Int, val sequence: Long, val key: Key)

    private var explored = 0

    private var abortBound = 0

    private fun search(upperBound: Int): Pair<List<Int>, Int>? {
        val known = HashMap<Key, Info>()
        val queue = PriorityQueue(compareBy<Entry>({ it.estimate }, { -it.cost }, { it.sequence }))
        var sequence = 0L
        known[start] = Info(0, null, -1)
        queue += Entry(heuristic(start), 0, sequence++, start)
        explored = 0

        while (queue.isNotEmpty()) {
            val entry = queue.remove()
            val info = known.getValue(entry.key)
            if (entry.cost > info.cost) continue
            if (entry.key.admitted == all) return reconstruct(entry.key, known) to entry.cost
            abortBound = minOf(entry.estimate, upperBound)
            if (++explored > stateLimit) return null

            for (move in moves(entry.key)) {
                val cost = entry.cost + move.cost
                val estimate = cost + if (move.goal) 0 else heuristic(move.next)
                if (estimate >= upperBound) continue
                val previous = known[move.next]
                if (previous != null && previous.cost <= cost) continue
                if (previous == null && known.size >= stateLimit * 3) return null
                known[move.next] = Info(cost, entry.key, move.task)
                queue += Entry(estimate, cost, sequence++, move.next)
            }
        }
        return emptyList<Int>() to upperBound
    }

    private fun heuristic(key: Key): Int {
        if (key.admitted == all) return 0
        val first = if (key.admitted == 0L) write else 0
        val root = graph.rootIndex

        var entries = 0
        var jackson = 0
        var unadmitted = 0
        for (task in byTail) {
            if (key.admitted and (1L shl task) != 0L) continue
            unadmitted++
            entries += duration[task]
            jackson = maxOf(jackson, entries + tailTime[task])
        }
        var bound = jackson + first

        var writes = 0
        for (index in 0 until pendingCount(key)) {
            val owner = pendingTask(key, index)
            val exit = pendingExit(key, index)
            if (exit >= -1) writes++
            if (owner == ANY) continue
            for (consumer in graph.consumers[owner]) {
                if (key.admitted and (1L shl consumer) == 0L) bound = maxOf(bound, exit + 2 + chainTime[consumer] + write)
            }
        }

        if (config.singleChannel) {
            val rootGap = if (key.admitted and (1L shl root) == 0L) layers * duration[root] else 0
            bound = maxOf(bound, 2 * unadmitted + writes + rootGap - if (key.admitted == 0L) 0 else 1)
        }
        return bound
    }

    private fun reconstruct(goal: Key, known: Map<Key, Info>): List<Int> {
        val order = ArrayDeque<Int>()
        var key: Key? = goal
        while (key != null) {
            val info = known.getValue(key)
            if (info.parent != null) order.addFirst(info.task)
            key = info.parent
        }
        return order.toList()
    }

    companion object {
        const val DEFAULT_STATE_LIMIT = 400_000
        private const val MAX_SEARCH_TASKS = 62
        private const val OFFSET_RANGE = 1 shl 20
        private const val ANY = 100
    }
}
