package com.danylom73.pipeline

data class PipelineMetrics(
    val sequentialTime: Int,
    val parallelTime: Int,
    val totalLayers: Int,
    val activeLayers: Int,
    val operations: Int,
    val blockedTime: Int,
    val layerUtilization: List<Double>,
) {
    val speedup: Double
        get() = sequentialTime.toDouble() / parallelTime

    val efficiencyActive: Double
        get() = speedup / activeLayers

    val efficiencyTotal: Double
        get() = speedup / totalLayers

    companion object {
        fun of(run: PipelineRun): PipelineMetrics {
            val layers = run.config.layers
            val work = (0 until layers).map(run::workOn)
            return PipelineMetrics(
                sequentialTime = layers * run.graph.totalWork + 2 * PipelineConfig.MEMORY_ACCESS_TIME,
                parallelTime = run.makespan,
                totalLayers = layers,
                activeLayers = work.count { it > 0 },
                operations = run.graph.size,
                blockedTime = run.blockedTime,
                layerUtilization = work.map { it.toDouble() / run.makespan },
            )
        }
    }
}
