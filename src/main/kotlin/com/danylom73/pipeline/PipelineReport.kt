package com.danylom73.pipeline

import com.danylom73.cli.TerminalColors
import java.util.Locale

internal object PipelineReport {
    fun parameters(config: PipelineConfig): String = buildString {
        append("Система: конвеєр з динамічною перебудовою такту; шарів: ${config.layers}; ")
        append("пам'ять: ${config.memory.description}.\n")
        append("Час операцій: ${config.describeTimes()}.\n")
        append("Кожна задача проходить усі шари по черзі й у кожному працює стільки, скільки триває її операція; ")
        append("у наступний шар вона переходить, щойно той звільниться, тож довга операція затримує задачі позаду.\n")
        append("Перед входом у шар 1 операція читає операнди (Read), після шару ${config.layers} записує результат (Write); ")
        append("прочитати можна лише вже записаний результат.\n")
        append(if (config.singleChannel) {
            "Один канал пам'яті: читання й запис не можуть відбуватися в одному такті генератора."
        } else {
            "Кілька каналів пам'яті: читання й запис можуть відбуватися одночасно."
        })
    }

    fun tasks(graph: TaskGraph): String = table(
        listOf("№", "Операція", "Тип", "Час", "Ярус"),
        graph.tasks.map { listOf("#${it.id}", it.text, it.symbol, it.duration.toString(), it.level.toString()) },
    )

    fun schedule(run: PipelineRun): String {
        val layers = run.config.layers
        val header = listOf("Задача", "Читання") + (1..layers).map { "Шар $it" } + listOf("Запис")
        val rows = run.passages.map { passage ->
            val task = run.graph.tasks[passage.task]
            listOf("${task.label} (${task.duration})", interval(passage.read.start, passage.read.end)) +
                (0 until layers).map { layer ->
                    val work = interval(passage.enter[layer], passage.finish[layer])
                    if (passage.depart[layer] > passage.finish[layer]) {
                        "$work, стоїть ${interval(passage.finish[layer], passage.depart[layer])}"
                    } else {
                        work
                    }
                } + listOf(interval(passage.write.start, passage.write.end))
        }
        return table(header, rows) +
            "\nЗадачі перелічено в порядку входу в шар 1; «стоїть» — наступний шар ще зайнятий довшою задачею."
    }

    fun ticks(run: PipelineRun): String {
        val layers = run.config.layers
        val rows = (1..run.makespan).map { tick ->
            val read = run.accesses.firstOrNull { it.kind == AccessKind.READ && it.start < tick && tick <= it.end }
            val write = run.accesses.firstOrNull { it.kind == AccessKind.WRITE && it.start < tick && tick <= it.end }
            listOf(tick.toString(), read?.let { "${it.task + 1} =>" }.orEmpty()) +
                (0 until layers).map { layer ->
                    val segment = run.segments.firstOrNull { it.layer == layer && it.start < tick && tick <= it.end }
                    when (segment?.kind) {
                        null -> ""
                        SegmentKind.WORK -> "[${segment.task + 1}]"
                        SegmentKind.WAIT -> "(${segment.task + 1})"
                    }
                } + listOf(write?.let { "=> ${it.task + 1}" }.orEmpty())
        }
        return table(listOf("T", "Read") + (1..layers).map { "S$it" } + listOf("Write"), rows) +
            "\nk => — читання операндів задачі k; [k] — задача k працює в шарі; (k) — задача k стоїть у шарі; => k — запис результату."
    }

    fun metrics(metrics: PipelineMetrics, run: PipelineRun, schedule: Schedule, other: Pair<MemoryModel, Schedule>?): String = buildString {
        val layers = metrics.totalLayers
        val work = run.graph.totalWork
        val access = 2 * PipelineConfig.MEMORY_ACCESS_TIME
        appendLine("Послідовний час:   T1 = L · Σt + 2 = $layers · $work + $access = ${metrics.sequentialTime} " +
            "(операції по одній + перше читання й останній запис)")
        appendLine("Паралельний час:   Tp = ${metrics.parallelTime} (від першого читання до останнього запису)")
        appendLine("Прискорення:       Ky = T1 / Tp = ${metrics.sequentialTime} / ${metrics.parallelTime} = ${format(metrics.speedup)}")
        appendLine("Задіяно шарів:     ${metrics.activeLayers} з $layers")
        appendLine("Ефективність:      Ke = Ky / ${metrics.activeLayers} = ${format(metrics.efficiencyActive)} (щодо задіяних шарів)")
        appendLine("                   Ke = Ky / $layers = ${format(metrics.efficiencyTotal)} (щодо загальної кількості шарів)")
        appendLine("Завантаження Cef:  " + metrics.layerUtilization.mapIndexed { index, value -> "S${index + 1} — ${format(value)}" }.joinToString(", "))
        if (metrics.blockedTime > 0) appendLine("Очікування в шарах: ${metrics.blockedTime} т. (наступний шар був зайнятий)")
        val method = if (schedule.optimal) {
            TerminalColors.green("оптимальний") + " (пошук A*, переглянуто станів: ${schedule.exploredStates}; жадібний розклад: Tp = ${schedule.greedyMakespan})"
        } else {
            val bound = if (schedule.lowerBound > 0) "; доведено, що оптимальний Tp ≥ ${schedule.lowerBound}" else ""
            TerminalColors.yellow("евристичний") + " (повний пошук перевищив ліміт станів, узято найкращий жадібний розклад$bound)"
        }
        append("Розклад:           $method")
        if (other != null) {
            val (memory, alternative) = other
            appendLine()
            append("Для порівняння:    ${memory.title} пам'ять (${memory.channels} режим) — Tp = ${alternative.makespan}, " +
                "Ky = ${format(metrics.sequentialTime.toDouble() / alternative.makespan)}")
            if (!alternative.optimal) append(" (евристичний розклад)")
        }
    }

    fun format(value: Double): String = String.format(Locale.US, "%.3f", value)

    private fun interval(start: Int, end: Int): String = "$start–$end"

    fun table(header: List<String>, rows: List<List<String>>): String {
        val widths = header.indices.map { column -> (rows.map { it[column] } + header[column]).maxOf(String::length) }
        fun line(left: Char, middle: Char, right: Char) = widths.joinToString(middle.toString(), left.toString(), right.toString()) { "─".repeat(it + 2) }
        fun row(cells: List<String>) = cells.mapIndexed { index, cell -> " " + cell.padEnd(widths[index]) + " " }
            .joinToString("│", "│", "│")
        return buildString {
            appendLine(line('┌', '┬', '┐'))
            appendLine(row(header))
            appendLine(line('├', '┼', '┤'))
            rows.forEach { appendLine(row(it)) }
            append(line('└', '┴', '┘'))
        }
    }
}
