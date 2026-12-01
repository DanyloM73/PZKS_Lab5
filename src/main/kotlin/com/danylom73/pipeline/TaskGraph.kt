package com.danylom73.pipeline

import com.danylom73.expression.Expression
import com.danylom73.parallel.ParallelPlan
import java.util.IdentityHashMap

data class Task(
    val index: Int,
    val symbol: String,
    val timeKey: String,
    val duration: Int,
    val operands: List<Int>,
    val text: String,
    val level: Int,
) {
    val id: Int
        get() = index + 1

    val label: String
        get() = "#$id $symbol"
}

class TaskGraph private constructor(val tasks: List<Task>) {
    val size: Int
        get() = tasks.size

    val consumers: List<List<Int>> = List(tasks.size) { index -> tasks.filter { index in it.operands }.map(Task::index) }

    val rootIndex: Int = tasks.indices.singleOrNull { consumers[it].isEmpty() } ?: tasks.lastIndex

    val depth: Int = tasks.maxOfOrNull(Task::level) ?: 0

    val totalWork: Int = tasks.sumOf(Task::duration)

    val criticalPath: IntArray = IntArray(tasks.size).also { path ->
        for ((index, _, _, duration) in tasks.sortedByDescending(Task::level)) {
            path[index] = duration + (consumers[index].maxOfOrNull { path[it] } ?: 0)
        }
    }

    companion object {
        fun from(plan: ParallelPlan, config: PipelineConfig): TaskGraph {
            val indexByNode = IdentityHashMap<Expression, Int>()
            plan.operations.forEachIndexed { index, operation -> indexByNode[operation.expression] = index }

            fun reference(node: Expression): String = indexByNode[node]?.let { "#${it + 1}" } ?: when (node) {
                is Expression.Value -> node.text
                else -> error("Операнд без номера: $node")
            }

            val tasks = plan.operations.mapIndexed { index, operation ->
                val node = operation.expression
                val (symbol, key, text) = when (node) {
                    is Expression.Binary -> Triple(node.operator, node.operator, "${reference(node.left)} ${node.operator} ${reference(node.right)}")
                    is Expression.Unary -> Triple(
                        "(${node.operator})",
                        if (node.operator == "-") PipelineConfig.NEGATION else node.operator,
                        "${node.operator}${reference(node.operand)}",
                    )
                    is Expression.Call -> Triple(node.name, node.name, "${node.name}(${node.arguments.joinToString(", ") { reference(it) }})")
                    is Expression.Value -> error("Значення не є операцією")
                }
                Task(
                    index = index,
                    symbol = symbol,
                    timeKey = key,
                    duration = config.timeOf(key),
                    operands = children(node).mapNotNull(indexByNode::get).distinct(),
                    text = text,
                    level = operation.level,
                )
            }
            return TaskGraph(tasks)
        }

        private fun children(node: Expression): List<Expression> = when (node) {
            is Expression.Value -> emptyList()
            is Expression.Unary -> listOf(node.operand)
            is Expression.Binary -> listOf(node.left, node.right)
            is Expression.Call -> node.arguments
        }
    }
}
