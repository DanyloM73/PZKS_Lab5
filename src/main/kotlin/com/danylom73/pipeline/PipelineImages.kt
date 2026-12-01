package com.danylom73.pipeline

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

object PipelineImages {
    private val BACKGROUND = Color(0xFFFFFF)
    private val TEXT = Color(0x1F2328)
    private val MUTED = Color(0x6B7280)
    private val GRID = Color(0xE5E7EB)
    private val LANE = Color(0xF9FAFB)
    private val WAIT = Color(0xD1D5DB)
    private val READ = Color(0x7DC4E4)
    private val WRITE = Color(0xF28B82)
    private val OPERATION_COLORS = mapOf(
        "+" to Color(0x5B9BD5),
        "-" to Color(0xC27BA0),
        "*" to Color(0x6AA84F),
        "/" to Color(0xF6A54C),
        PipelineConfig.NEGATION to Color(0x8E7CC3),
    )
    private val FUNCTION_COLOR = Color(0x45A5A5)

    private fun colorOf(task: Task): Color = OPERATION_COLORS[task.timeKey] ?: FUNCTION_COLOR

    private class Lane(val title: String, val top: Int, val height: Int)

    fun gantt(run: PipelineRun, expression: String, file: File) {
        val layers = run.config.layers
        val makespan = max(run.makespan, 1)
        val scale = (1200.0 / makespan).coerceIn(14.0, 48.0)
        val left = 96
        val right = 36
        val top = 78
        val gap = 8
        val chartWidth = (makespan * scale).toInt()
        val width = max(left + chartWidth + right, 860)

        val lanes = mutableListOf<Lane>()
        var y = top + 6
        fun lane(title: String, height: Int) = Lane(title, y, height).also { lanes += it; y += height + gap }
        val readLane = lane("Читання", 30)
        val layerLanes = (1..layers).map { lane("Шар $it", 46) }
        val writeLane = lane("Запис", 30)
        val axisY = y - gap + 6
        val height = axisY + 120

        draw(width, height, file) { g ->
            fun x(time: Int) = left + (time * scale).toInt()

            g.font = Font(Font.MONOSPACED, Font.BOLD, 16)
            g.color = TEXT
            g.drawString("Діаграма Ганта: конвеєр з динамічною перебудовою такту", left, 28)
            g.font = Font(Font.MONOSPACED, Font.PLAIN, 13)
            g.color = MUTED
            g.drawString(fit(g, "Вираз: $expression", width - left - right), left, 48)

            val step = when {
                scale >= 30 -> 1
                scale >= 16 -> 2
                else -> 5
            }
            g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(3f, 3f), 0f)
            g.color = GRID
            for (time in 0..makespan step step) g.drawLine(x(time), readLane.top - 4, x(time), axisY)
            g.stroke = BasicStroke(1f)

            for (lane in lanes) {
                g.font = Font(Font.MONOSPACED, if (lane in layerLanes) Font.BOLD else Font.PLAIN, 13)
                g.color = if (lane in layerLanes) TEXT else MUTED
                g.drawString(lane.title, 14, lane.top + lane.height / 2 + 5)
                g.color = LANE
                g.fillRect(left, lane.top, chartWidth, lane.height)
            }

            fun bar(lane: Lane, start: Int, end: Int, fill: Color, labels: List<String>, textColor: Color = TEXT) {
                val x0 = x(start)
                val x1 = x(end)
                g.color = fill
                g.fillRect(x0, lane.top, x1 - x0, lane.height)
                g.color = fill.darker()
                g.drawRect(x0, lane.top, x1 - x0, lane.height)
                g.font = Font(Font.MONOSPACED, Font.BOLD, 12)
                g.color = textColor
                val text = labels.firstOrNull { g.fontMetrics.stringWidth(it) + 6 <= x1 - x0 } ?: ""
                centered(g, text, x0, x1, lane.top + lane.height / 2)
            }

            for ((layer, start, end, kind, task1) in run.segments) {
                val task = run.graph.tasks[task1]
                when (kind) {
                    SegmentKind.WORK -> bar(layerLanes[layer], start, end, colorOf(task), listOf(task.label, "#${task.id}"))
                    SegmentKind.WAIT -> bar(layerLanes[layer], start, end, WAIT, listOf("#${task.id}", ""), MUTED)
                }
            }
            for ((kind, task, start, end) in run.accesses) {
                val id = task + 1
                when (kind) {
                    AccessKind.READ -> bar(readLane, start, end, READ, listOf("R #$id", "$id"))
                    AccessKind.WRITE -> bar(writeLane, start, end, WRITE, listOf("W #$id", "$id"))
                }
            }

            g.color = TEXT
            g.drawLine(left, axisY, left + chartWidth, axisY)
            g.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
            for (time in 0..makespan step step) {
                g.drawLine(x(time), axisY, x(time), axisY + 4)
                centered(g, time.toString(), x(time), x(time), axisY + 14)
            }
            if (makespan % step != 0) {
                g.drawLine(x(makespan), axisY, x(makespan), axisY + 4)
                centered(g, makespan.toString(), x(makespan), x(makespan), axisY + 14)
            }
            g.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            centered(g, "Час (такти генератора)", left, left + chartWidth, axisY + 32)

            val used = run.graph.tasks.map { it.timeKey }.distinct()
            val legend = buildList {
                OPERATION_COLORS.forEach { (key, color) -> if (key in used) add(color to legendName(key)) }
                if (used.any { it !in OPERATION_COLORS }) add(FUNCTION_COLOR to "функція")
                add(WAIT to "операція стоїть у шарі")
                add(READ to "R — читання операндів")
                add(WRITE to "W — запис результату")
            }
            var legendX = left
            var legendY = axisY + 58
            g.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            for ((color, name) in legend) {
                val itemWidth = 22 + g.fontMetrics.stringWidth(name) + 22
                if (legendX + itemWidth > width - right) {
                    legendX = left
                    legendY += 22
                }
                g.color = color
                g.fillRect(legendX, legendY - 11, 14, 14)
                g.color = color.darker()
                g.drawRect(legendX, legendY - 11, 14, 14)
                g.color = TEXT
                g.drawString(name, legendX + 20, legendY + 1)
                legendX += itemWidth
            }
        }
    }

    fun taskGraph(graph: TaskGraph, expression: String, file: File) {
        val placed = BooleanArray(graph.size)
        var nextColumn = 0
        val x = DoubleArray(graph.size)
        fun place(task: Int) {
            val operands = graph.tasks[task].operands
            if (operands.isEmpty()) {
                x[task] = (nextColumn++).toDouble()
            } else {
                operands.forEach(::place)
                x[task] = operands.map { x[it] }.average()
            }
            placed[task] = true
        }
        place(graph.rootIndex)
        graph.tasks.filter { !placed[it.index] }.forEach { place(it.index) }

        val spacing = 92
        val levelHeight = 96
        val radius = 26
        val left = 50
        val top = 92
        val columns = max(nextColumn, 1)
        val width = max(left * 2 + (columns - 1) * spacing + 2 * radius, 520)
        val offset = (width - ((columns - 1) * spacing)) / 2.0
        val height = top + (graph.depth - 1) * levelHeight + 2 * radius + 60

        fun cx(task: Int) = offset + x[task] * spacing
        fun cy(task: Int) = top + radius + (graph.tasks[task].level - 1) * levelHeight.toDouble()

        draw(width, height, file) { g ->
            g.font = Font(Font.MONOSPACED, Font.BOLD, 16)
            g.color = TEXT
            g.drawString("Граф задачі", 24, 30)
            g.font = Font(Font.MONOSPACED, Font.PLAIN, 13)
            g.color = MUTED
            g.drawString(fit(g, "Вираз: $expression", width - 48), 24, 50)
            g.drawString("Вершина: номер задачі та вага[операція]", 24, 68)

            g.stroke = BasicStroke(1.6f)
            for ((index, _, _, _, operands) in graph.tasks) {
                for (operand in operands) {
                    arrow(g, cx(operand), cy(operand), cx(index), cy(index), radius.toDouble())
                }
            }
            for (task in graph.tasks) {
                val circle = Ellipse2D.Double(cx(task.index) - radius, cy(task.index) - radius, 2.0 * radius, 2.0 * radius)
                g.color = Color(0xDCFCE7)
                g.fill(circle)
                g.color = Color(0x15803D)
                g.draw(circle)
                g.drawLine((cx(task.index) - radius + 6).toInt(), cy(task.index).toInt(), (cx(task.index) + radius - 6).toInt(), cy(task.index).toInt())
                g.color = TEXT
                g.font = Font(Font.MONOSPACED, Font.BOLD, 13)
                centered(g, task.id.toString(), cx(task.index).toInt(), cx(task.index).toInt(), (cy(task.index) - 10).toInt())
                g.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
                centered(g, "${task.duration}[${task.symbol}]", cx(task.index).toInt(), cx(task.index).toInt(), (cy(task.index) + 11).toInt())
            }
        }
    }

    private fun legendName(key: String): String = when (key) {
        PipelineConfig.NEGATION -> "унарний мінус"
        else -> "операція $key"
    }

    private fun arrow(g: Graphics2D, x0: Double, y0: Double, x1: Double, y1: Double, radius: Double) {
        val angle = atan2(y1 - y0, x1 - x0)
        val sx = x0 + cos(angle) * radius
        val sy = y0 + sin(angle) * radius
        val ex = x1 - cos(angle) * radius
        val ey = y1 - sin(angle) * radius
        g.color = Color(0x4B5563)
        g.drawLine(sx.toInt(), sy.toInt(), ex.toInt(), ey.toInt())
        val head = Path2D.Double()
        head.moveTo(ex, ey)
        head.lineTo(ex - 10 * cos(angle - 0.4), ey - 10 * sin(angle - 0.4))
        head.lineTo(ex - 10 * cos(angle + 0.4), ey - 10 * sin(angle + 0.4))
        head.closePath()
        g.fill(head)
    }

    private fun centered(g: Graphics2D, text: String, x0: Int, x1: Int, centerY: Int) {
        if (text.isEmpty()) return
        val metrics = g.fontMetrics
        val textX = (x0 + x1) / 2 - metrics.stringWidth(text) / 2
        g.drawString(text, textX, centerY + (metrics.ascent - metrics.descent) / 2)
    }

    private fun fit(g: Graphics2D, text: String, maxWidth: Int): String {
        if (g.fontMetrics.stringWidth(text) <= maxWidth) return text
        var end = text.length
        while (end > 0 && g.fontMetrics.stringWidth(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    private fun draw(width: Int, height: Int, file: File, painter: (Graphics2D) -> Unit) {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.color = BACKGROUND
            g.fillRect(0, 0, width, height)
            painter(g)
        } finally {
            g.dispose()
        }
        file.parentFile?.mkdirs()
        ImageIO.write(image, "png", file)
    }
}
