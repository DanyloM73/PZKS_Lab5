package com.danylom73.pipeline

enum class SegmentKind {
    WORK,
    WAIT,
}

data class Segment(val layer: Int, val start: Int, val end: Int, val kind: SegmentKind, val task: Int) {
    val length: Int
        get() = end - start
}

enum class AccessKind { READ, WRITE }

data class MemoryAccess(val kind: AccessKind, val task: Int, val start: Int, val end: Int)

data class Passage(
    val task: Int,
    val read: MemoryAccess,
    val enter: List<Int>,
    val finish: List<Int>,
    val depart: List<Int>,
    val write: MemoryAccess,
)

class PipelineRun(
    val graph: TaskGraph,
    val config: PipelineConfig,
    val passages: List<Passage>,
    val segments: List<Segment>,
    val accesses: List<MemoryAccess>,
) {
    val makespan: Int = accesses.maxOfOrNull(MemoryAccess::end) ?: 0

    val blockedTime: Int
        get() = segments.filter { it.kind == SegmentKind.WAIT }.sumOf(Segment::length)

    fun readOf(task: Int): MemoryAccess? = accesses.firstOrNull { it.kind == AccessKind.READ && it.task == task }

    fun writeOf(task: Int): MemoryAccess? = accesses.firstOrNull { it.kind == AccessKind.WRITE && it.task == task }

    fun workOn(layer: Int): Int = segments.filter { it.layer == layer && it.kind == SegmentKind.WORK }.sumOf(Segment::length)
}

class PipelineSimulator(private val graph: TaskGraph, private val config: PipelineConfig) {
    private val layers = config.layers
    private val access = PipelineConfig.MEMORY_ACCESS_TIME

    fun run(order: List<Int>): PipelineRun {
        val n = graph.size
        val tasks = order.filter { it >= 0 }
        require(tasks.size == n && tasks.toSet().size == n) { "Порядок має містити кожну задачу рівно один раз." }
        val exitTime = IntArray(n) { -1 }
        val writes = mutableListOf<MemoryAccess>()
        val passages = mutableListOf<Passage>()
        val segments = mutableListOf<Segment>()
        val accesses = mutableListOf<MemoryAccess>()
        var previousDepart = IntArray(layers)

        for (task in tasks) {
            require(graph.tasks[task].operands.all { exitTime[it] >= 0 }) {
                "Задачу #${task + 1} подано раніше за її операнди."
            }
            val start = entryTime(task, previousDepart[0], exitTime, writes, passages)
            val duration = graph.tasks[task].duration
            val enter = IntArray(layers)
            val finish = IntArray(layers)
            val depart = IntArray(layers)
            enter[0] = start
            for (layer in 0 until layers) {
                finish[layer] = enter[layer] + duration
                depart[layer] = if (layer < layers - 1) maxOf(finish[layer], previousDepart[layer + 1]) else finish[layer]
                if (layer < layers - 1) enter[layer + 1] = depart[layer]
                segments += Segment(layer, enter[layer], finish[layer], SegmentKind.WORK, task)
                if (depart[layer] > finish[layer]) segments += Segment(layer, finish[layer], depart[layer], SegmentKind.WAIT, task)
            }
            val read = MemoryAccess(AccessKind.READ, task, start - access, start)
            val exit = depart[layers - 1]
            val write = MemoryAccess(AccessKind.WRITE, task, exit, exit + access)
            exitTime[task] = exit
            writes += write
            accesses += read
            accesses += write
            passages += Passage(task, read, enter.toList(), finish.toList(), depart.toList(), write)
            previousDepart = depart
        }
        return PipelineRun(graph, config, passages, segments, accesses.sortedBy(MemoryAccess::start))
    }

    private fun entryTime(
        task: Int,
        layerFree: Int,
        exitTime: IntArray,
        writes: List<MemoryAccess>,
        passages: List<Passage>,
    ): Int {
        var start = maxOf(layerFree, access)
        for (operand in graph.tasks[task].operands) start = maxOf(start, exitTime[operand] + 2 * access)
        var moved = true
        while (moved) {
            moved = false
            for (passage in passages) {
                for (layer in 1 until layers) {
                    if (passage.enter[layer] < start && start < passage.depart[layer]) {
                        start = passage.depart[layer]
                        moved = true
                    }
                }
            }
            if (config.singleChannel && writes.any { it.start < start && start - access < it.end }) {
                start++
                moved = true
            }
        }
        return start
    }
}
