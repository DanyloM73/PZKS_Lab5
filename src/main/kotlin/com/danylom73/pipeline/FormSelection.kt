package com.danylom73.pipeline

import com.danylom73.equivalence.EquivalentForms
import com.danylom73.expression.Expression
import com.danylom73.expression.ExpressionFormatter
import com.danylom73.parallel.ParallelExpressionOptimizer
import com.danylom73.parallel.ParallelPlan

data class FormCandidate(val source: String, val expression: Expression) {
    val text: String = ExpressionFormatter.format(expression)
    val plan: ParallelPlan = ParallelPlan.from(expression)
}

data class FormEvaluation(val candidate: FormCandidate, val greedyMakespan: Int, val schedule: Schedule?) {
    val makespan: Int
        get() = schedule?.makespan ?: greedyMakespan
}

class FormSelection(val evaluations: List<FormEvaluation>, val considered: Int) {
    val best: FormEvaluation
        get() = evaluations.first()

    val baseline: FormEvaluation
        get() = evaluations.first { it.candidate.source == BASELINE }

    companion object {
        const val BASELINE = "паралельна форма"
        private const val EXACT_CANDIDATES = 4

        fun select(original: Expression, lr2: Expression, config: PipelineConfig): FormSelection {
            val optimizer = ParallelExpressionOptimizer()
            val candidates = LinkedHashMap<String, FormCandidate>()
            fun add(source: String, expression: Expression) {
                val candidate = FormCandidate(source, expression)
                if (candidate.plan.operations.isNotEmpty()) candidates.putIfAbsent(candidate.text, candidate)
            }

            add(BASELINE, lr2)
            val commutative = EquivalentForms.commutative(original)
            add("комутативний закон, форма №${commutative.best.id}", commutative.best.tree())
            val distributive = EquivalentForms.distributive(original)
            for (form in distributive.forms.drop(1)) {
                add("дистрибутивний закон, форма №${form.id}", form.tree())
                add("дистрибутивний закон, форма №${form.id} + оптимізація", optimizer.optimize(form.tree()))
            }

            val screened = candidates.values.map { candidate ->
                val graph = TaskGraph.from(candidate.plan, config)
                FormEvaluation(candidate, DynamicPipelineScheduler(graph, config, stateLimit = 0).schedule().makespan, null)
            }.sortedWith(compareBy({ it.greedyMakespan }, { it.candidate.plan.operations.size }))

            val exact = (screened.take(EXACT_CANDIDATES) + screened.first { it.candidate.source == BASELINE })
                .distinctBy { it.candidate.text }
                .map { evaluation ->
                    val graph = TaskGraph.from(evaluation.candidate.plan, config)
                    evaluation.copy(schedule = DynamicPipelineScheduler(graph, config).schedule())
                }
                .sortedWith(compareBy({ it.makespan }, { it.candidate.source != BASELINE }, { it.candidate.plan.operations.size }))
            return FormSelection(exact, candidates.size)
        }
    }
}
