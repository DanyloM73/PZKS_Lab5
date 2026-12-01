package com.danylom73.pipeline

import com.danylom73.analysis.SupportedFunctions

enum class MemoryModel(val title: String, val channels: String, private val aliases: Set<String>) {
    DISTRIBUTED("розподілена", "багатоканальний", setOf("distributed", "розподілена", "multi", "багатоканальний")),
    SHARED("спільна", "одноканальний", setOf("shared", "спільна", "single", "одноканальний")),
    ;

    val description: String
        get() = "$title ($channels режим)"

    companion object {
        fun find(name: String): MemoryModel? = entries.firstOrNull { name.trim().lowercase() in it.aliases }
    }
}

data class PipelineConfig(
    val layers: Int = 2,
    val memory: MemoryModel = MemoryModel.DISTRIBUTED,
    val times: Map<String, Int> = DEFAULT_TIMES,
) {
    init {
        require(layers in 1..MAX_LAYERS) { "Кількість шарів має бути від 1 до $MAX_LAYERS." }
        require(times.values.all { it > 0 }) { "Час операції має бути додатним цілим числом." }
    }

    val singleChannel: Boolean
        get() = memory == MemoryModel.SHARED

    fun timeOf(key: String): Int = times[key] ?: times.getValue(FUNCTION)

    fun describeTimes(): String = times.entries.joinToString(", ") { (key, value) -> "${TIME_TITLES[key] ?: key} = $value" } +
        ", читання/запис = $MEMORY_ACCESS_TIME"

    fun withTimes(specification: String): PipelineConfig = copy(times = parseTimes(specification, times))

    companion object {
        const val MAX_LAYERS = 8
        const val MEMORY_ACCESS_TIME = 1
        const val FUNCTION = "fn"
        const val NEGATION = "neg"

        val DEFAULT_TIMES: Map<String, Int> = linkedMapOf(
            "+" to 1,
            "-" to 1,
            "*" to 2,
            "/" to 4,
            NEGATION to 1,
            FUNCTION to 4,
        )

        private val TIME_TITLES = mapOf(
            NEGATION to "унарний -",
            FUNCTION to "функції",
        )

        fun parseTimes(specification: String, base: Map<String, Int> = DEFAULT_TIMES): Map<String, Int> {
            val result = LinkedHashMap(base)
            val entries = specification.split(',', ';', ' ').map(String::trim).filter(String::isNotEmpty)
            require(entries.isNotEmpty()) { "Вкажіть час операцій, наприклад +:1,*:2,/:4." }
            for (entry in entries) {
                val separator = entry.indexOfFirst { it == ':' || it == '=' }
                require(separator > 0) { "Не вдалося розібрати «$entry»: очікується запис op:час, наприклад *:2." }
                val key = entry.substring(0, separator).trim()
                val value = entry.substring(separator + 1).trim().toIntOrNull()
                require(key in KNOWN_KEYS || SupportedFunctions.find(key) != null) {
                    "Невідома операція «$key». Доступні: + - * / neg fn або назва функції " +
                        "(час читання й запису фіксований — $MEMORY_ACCESS_TIME)."
                }
                require(value != null && value > 0) { "Час для «$key» має бути додатним цілим числом." }
                result[key] = value
            }
            return result
        }

        private val KNOWN_KEYS = setOf("+", "-", "*", "/", NEGATION, FUNCTION)
    }
}
