package com.danylom73.cli

import com.danylom73.analysis.AnalysisError
import com.danylom73.analysis.ArithmeticExpressionAnalyzer
import com.danylom73.analysis.ErrorCategory
import com.danylom73.analysis.SupportedFunctions
import com.danylom73.equivalence.EquivalenceReport
import com.danylom73.equivalence.EquivalenceResult
import com.danylom73.equivalence.EquivalentForms
import com.danylom73.expression.Expression
import com.danylom73.expression.ExpressionFormatter
import com.danylom73.expression.ExpressionParser
import com.danylom73.parallel.ParallelExpressionOptimizer
import com.danylom73.parallel.ParallelPlan
import com.danylom73.pipeline.DynamicPipelineScheduler
import com.danylom73.pipeline.FormSelection
import com.danylom73.pipeline.MemoryModel
import com.danylom73.pipeline.PipelineConfig
import com.danylom73.pipeline.PipelineImages
import com.danylom73.pipeline.PipelineMetrics
import com.danylom73.pipeline.PipelineReport
import com.danylom73.pipeline.PipelineSimulator
import com.danylom73.pipeline.TaskGraph
import com.danylom73.semantic.SemanticChecker
import java.io.File

private enum class Mode(val command: String, val shortCommand: String, val prompt: String, val title: String) {
    PIPELINE("pipeline", "pipe", "динамічний конвеєр", "моделювання конвеєра з динамічною перебудовою такту"),
    PARALLEL("parallel", "par", "паралельна форма", "побудова паралельної форми виразу"),
    COMMUTATIVE("commutative", "comm", "комутативність", "еквівалентні форми за комутативним законом"),
    DISTRIBUTIVE("distributive", "dist", "дистрибутивність", "еквівалентні форми за дистрибутивним законом"),
    ;

    companion object {
        fun find(name: String): Mode? = entries.firstOrNull { name == it.command || name == it.shortCommand }

        val names: String
            get() = entries.joinToString(", ") { "${it.command} (${it.shortCommand})" }
    }
}

private class Settings {
    var mode = Mode.PIPELINE
    var pipeline = PipelineConfig()
    var outputDirectory = File("output")
    var images = true
    var ticks = true
    var forms = false

    fun describe(): String = buildString {
        appendLine("Режим: ${mode.title}.")
        appendLine("Шарів конвеєра: ${pipeline.layers}; пам'ять: ${pipeline.memory.description}.")
        appendLine("Час операцій: ${pipeline.describeTimes()}.")
        appendLine("Таблиця по тактах генератора (:ticks): ${onOff(ticks)}; вибір найкращої еквівалентної форми (:forms): ${onOff(forms)}.")
        append("Зображення (:images): ${if (images) "у папку ${outputDirectory.path}" else "вимкнено"}.")
    }

    fun apply(name: String, value: String): String? = try {
        when (name) {
            "mode" -> {
                val found = Mode.find(value.lowercase())
                if (found != null) mode = found
                if (found == null) "Невідомий режим «$value». Доступні: ${Mode.names}." else null
            }
            "layers" -> {
                val layers = value.toIntOrNull()?.takeIf { it in 1..PipelineConfig.MAX_LAYERS }
                if (layers != null) pipeline = pipeline.copy(layers = layers)
                if (layers == null) "Кількість шарів має бути цілим числом від 1 до ${PipelineConfig.MAX_LAYERS}." else null
            }
            "memory" -> {
                val memory = MemoryModel.find(value)
                if (memory != null) pipeline = pipeline.copy(memory = memory)
                if (memory == null) {
                    "Невідомий тип пам'яті «$value». Доступні: distributed або multi (розподілена, багатоканальний режим), " +
                        "shared або single (спільна, одноканальний режим)."
                } else {
                    null
                }
            }
            "times" -> {
                pipeline = pipeline.withTimes(value)
                null
            }
            "out" -> if (value.isBlank()) {
                "Вкажіть папку для зображень."
            } else {
                outputDirectory = File(value)
                images = true
                null
            }
            "ticks" -> toggle(value, ticks) { ticks = it }
            "forms" -> toggle(value, forms) { forms = it }
            "images" -> toggle(value, images) { images = it }
            else -> "Невідомий параметр «$name»."
        }
    } catch (error: IllegalArgumentException) {
        error.message
    }

    private fun toggle(value: String, current: Boolean, set: (Boolean) -> Unit): String? {
        when (value.lowercase()) {
            "" -> set(!current)
            "on", "true", "yes", "так" -> set(true)
            "off", "false", "no", "ні" -> set(false)
            else -> return "Очікується on або off."
        }
        return null
    }

    private fun onOff(value: Boolean) = if (value) "увімкнено" else "вимкнено"
}

private val FLAGS = setOf("ticks", "forms")

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val analyzer = ArithmeticExpressionAnalyzer()
    val settings = Settings()

    val expressionParts = mutableListOf<String>()
    var index = 0
    while (index < args.size) {
        val argument = args[index++]
        if (expressionParts.isNotEmpty() || !argument.startsWith("--")) {
            expressionParts += argument
            continue
        }
        val name = argument.removePrefix("--").substringBefore("=")
        val inline = argument.substringAfter("=", "")
        val error = when (name) {
            "no-images" -> settings.apply("images", "off")
            in FLAGS if "=" !in argument -> settings.apply(name, "on")
            in setOf("mode", "layers", "memory", "times", "out", "ticks", "forms", "images") ->
                settings.apply(name, inline.ifEmpty { args.getOrNull(index++).orEmpty() })

            else -> "Невідомий параметр «$argument». Приклад: --layers=2 --memory=distributed --times=+:1,*:2,/:4."
        }
        if (error != null) {
            println(TerminalColors.red(error))
            return
        }
    }

    if (expressionParts.isNotEmpty()) {
        val input = expressionParts.joinToString(" ")
        if (input.trim().equals(":functions", ignoreCase = true)) {
            printSupportedFunctions()
        } else {
            process(input, settings, analyzer)
        }
        return
    }

    println("\n${TerminalColors.bold(TerminalColors.cyan("Моделювання паралельної системи: конвеєр з динамічною перебудовою такту"))}")
    print(settings.describe())
    println()
    printHelp()
    var last: EquivalenceResult? = null
    while (true) {
        print("\n(${settings.mode.prompt}) > ")
        val line = readlnOrNull() ?: break
        val trimmed = line.trim()
        val word = trimmed.substringBefore(' ').lowercase()
        val rest = trimmed.substringAfter(' ', "").trim()
        val selectedMode = word.takeIf { it.startsWith(":") }?.let { Mode.find(it.removePrefix(":")) }
        when {
            trimmed.isEmpty() -> Unit
            word == ":exit" -> break
            word == ":help" -> printHelp()
            word == ":functions" -> printSupportedFunctions()
            word == ":params" -> println(settings.describe())
            selectedMode != null -> {
                settings.mode = selectedMode
                last = null
                println("Режим: ${settings.mode.title}.")
            }
            word in setOf(":layers", ":memory", ":times", ":out", ":ticks", ":forms", ":images") -> {
                val error = settings.apply(word.removePrefix(":"), rest)
                println(error?.let(TerminalColors::red) ?: settings.describe())
            }
            word == ":all" -> last?.let(EquivalenceReport::printAll) ?: println(noResultMessage(settings.mode))
            word == ":tree" -> printTree(last, rest, settings.mode)
            word.startsWith(":") -> println(TerminalColors.red("Невідома команда «$trimmed». :help — довідка."))
            else -> last = process(line, settings, analyzer)
        }
    }
}

private fun printHelp() {
    println("Режими: :pipeline — модель конвеєра; :parallel — паралельна форма;")
    println("        :commutative — комутативний закон; :distributive — дистрибутивний закон")
    println("        (скорочено :pipe, :par, :comm, :dist).")
    println("Параметри конвеєра: :layers N; :memory distributed|shared (багатоканальний|одноканальний); :times +:1,-:1,*:2,/:4,fn:4;")
    println("        :ticks — таблиця по тактах генератора; :forms — обирати найкращу еквівалентну форму;")
    println("        :images on|off, :out ПАПКА — збереження PNG; :params — поточні параметри.")
    println("Команди: :tree N — дерево форми N; :all — усі форми; :functions — перелік функцій; :exit — вихід.")
}

private fun process(expression: String, settings: Settings, analyzer: ArithmeticExpressionAnalyzer): EquivalenceResult? {
    val parsed = parse(expression, analyzer) ?: return null
    println(TerminalColors.green("Вираз коректний."))
    return when (settings.mode) {
        Mode.PIPELINE -> {
            simulatePipeline(expression.trim(), parsed, settings)
            null
        }
        Mode.PARALLEL -> {
            printParallelForm(parsed)
            null
        }
        Mode.COMMUTATIVE -> EquivalentForms.commutative(parsed).also(EquivalenceReport::print)
        Mode.DISTRIBUTIVE -> EquivalentForms.distributive(parsed).also(EquivalenceReport::print)
    }
}

private fun parse(expression: String, analyzer: ArithmeticExpressionAnalyzer): Expression? {
    val result = analyzer.analyze(expression)
    if (!result.isValid) {
        printErrors(expression, result.errors)
        return null
    }

    val parser = ExpressionParser(result.tokens)
    val parsed = parser.parse()
    val semanticErrors = SemanticChecker.check(expression, parsed, parser.sourceSpans)
    if (semanticErrors.isNotEmpty()) {
        printErrors(expression, semanticErrors)
        return null
    }
    return parsed
}

private fun section(title: String) {
    println()
    println(TerminalColors.bold(TerminalColors.cyan(title)))
}

private fun simulatePipeline(text: String, original: Expression, settings: Settings) {
    val config = settings.pipeline
    val optimization = ParallelExpressionOptimizer().optimizeWithTrace(original)
    val optimized = optimization.optimized
    val plan = ParallelPlan.from(optimized)

    section("1. Дерево паралельної форми")
    println("Застосовано оптимізацій: ${optimization.steps.size} (докладно — у режимі :parallel).")
    println("Паралельна форма: ${ExpressionFormatter.format(optimized)}")
    if (plan.operations.isEmpty()) {
        println(TerminalColors.yellow("Неможливо побудувати граф задачі та діаграму Ганта: після оптимізації вираз " +
            "зводиться до «${ExpressionFormatter.format(optimized)}» і не містить операцій."))
        return
    }
    println("Операцій: ${plan.operations.size}; ярусів: ${plan.depth}; максимальна ширина ярусу: ${plan.maximumWidth}.")
    println(plan.renderTree())

    var chosen = optimized
    var chosenPlan = plan
    if (settings.forms) {
        section("1а. Вибір еквівалентної форми за часом виконання в конвеєрі")
        val selection = FormSelection.select(original, optimized, config)
        println("Розглянуто форм: ${selection.considered}; точний розклад побудовано для найкращих:")
        println(PipelineReport.table(
            listOf("Джерело", "Форма", "Операцій", "Ярусів", "Tp"),
            selection.evaluations.map {
                listOf(it.candidate.source, it.candidate.text, it.candidate.plan.operations.size.toString(),
                    it.candidate.plan.depth.toString(), it.makespan.toString())
            },
        ))
        val best = selection.best
        if (best.candidate.source == FormSelection.BASELINE) {
            println("Найкращою лишається вихідна паралельна форма.")
        } else {
            chosen = best.candidate.expression
            chosenPlan = best.candidate.plan
            println(TerminalColors.green("Обрано ${best.candidate.source}: Tp = ${best.makespan} замість ${selection.baseline.makespan}."))
            println(chosenPlan.renderTree())
        }
    }

    val graph = TaskGraph.from(chosenPlan, config)
    section("2. Граф задачі")
    println("Операції пронумеровано за ярусами; #k — результат операції k.")
    println(PipelineReport.tasks(graph))

    section("3. Параметри системи")
    println(PipelineReport.parameters(config))

    val schedule = DynamicPipelineScheduler(graph, config).schedule()
    val run = PipelineSimulator(graph, config).run(schedule.order)
    check(run.makespan == schedule.makespan) { "Розбіжність моделі та планувальника" }

    section("4. Діаграма Ганта")
    println("Для кожної задачі: коли вона читає операнди, працює в кожному шарі та записує результат.")
    println(PipelineReport.schedule(run))
    if (settings.ticks) {
        println("\nПо тактах генератора (Read, S1…S${config.layers}, Write):")
        println(PipelineReport.ticks(run))
    }

    section("5. Показники роботи системи")
    val otherMemory = if (config.memory == MemoryModel.DISTRIBUTED) MemoryModel.SHARED else MemoryModel.DISTRIBUTED
    val otherConfig = config.copy(memory = otherMemory)
    val other = otherMemory to DynamicPipelineScheduler(TaskGraph.from(chosenPlan, otherConfig), otherConfig).schedule()
    println(PipelineReport.metrics(PipelineMetrics.of(run), run, schedule, other))

    if (settings.images) {
        val number = nextImageNumber(settings.outputDirectory)
        val gantt = File(settings.outputDirectory, "gantt-$number.png")
        val taskGraph = File(settings.outputDirectory, "graph-$number.png")
        val title = if (chosen === optimized) text else "$text  →  ${ExpressionFormatter.format(chosen)}"
        try {
            PipelineImages.gantt(run, title, gantt)
            PipelineImages.taskGraph(graph, title, taskGraph)
            println("\nЗображення: ${gantt.path} (діаграма Ганта), ${taskGraph.path} (граф задачі).")
        } catch (error: Exception) {
            println(TerminalColors.yellow("Не вдалося зберегти зображення: ${error.message}"))
        }
    }
}

private fun nextImageNumber(directory: File): String {
    val pattern = Regex("gantt-(\\d+)\\.png")
    val used = directory.listFiles()?.mapNotNull { pattern.matchEntire(it.name)?.groupValues?.get(1)?.toIntOrNull() } ?: emptyList()
    return ((used.maxOrNull() ?: 0) + 1).toString().padStart(2, '0')
}

private fun printParallelForm(original: Expression) {
    val optimization = ParallelExpressionOptimizer().optimizeWithTrace(original)
    val optimized = optimization.optimized
    val before = ParallelPlan.from(original)
    val after = ParallelPlan.from(optimized)

    println("\nПокрокова оптимізація:")
    println(optimization.renderSteps())
    println()
    println("Паралельна форма: ${ExpressionFormatter.format(optimized)}")
    println("Операцій: ${before.operations.size} → ${after.operations.size}; ярусів: ${before.depth} → ${after.depth}; " +
        "максимальна ширина: ${before.maximumWidth} → ${after.maximumWidth}.")
    println("\nДерево паралельної форми:")
    if (after.operations.isNotEmpty()) {
        println("Угорі операнди; рядок «ярус N» містить операції, які виконуються одночасно на N-му кроці.")
    }
    println(after.renderTree())
    println("\nНайраніший розклад виконання за ярусами:")
    println(after.renderSchedule())
}

private fun printTree(last: EquivalenceResult?, argument: String, mode: Mode) {
    if (last == null) {
        println(noResultMessage(mode))
        return
    }
    val form = argument.toIntOrNull()?.let(last::find)
    if (form == null) {
        println(TerminalColors.red("Вкажіть номер форми від 1 до ${last.forms.size}, наприклад :tree 2."))
        return
    }
    EquivalenceReport.printForm(form)
}

private fun noResultMessage(mode: Mode): String = if (mode == Mode.COMMUTATIVE || mode == Mode.DISTRIBUTIVE) {
    TerminalColors.yellow("Спочатку введіть вираз.")
} else {
    TerminalColors.yellow("Команда доступна лише в режимах :commutative і :distributive.")
}

private fun printErrors(expression: String, errors: List<AnalysisError>) {
    println(TerminalColors.red("Знайдено помилок: ${errors.size}"))
    println(ErrorHighlighter.format(expression, errors))
    errors.forEachIndexed { index, error ->
        val category = "[${error.category.displayName}]"
        val coloredCategory = when (error.category) {
            ErrorCategory.LEXICAL -> TerminalColors.yellow(category)
            ErrorCategory.SYNTACTIC, ErrorCategory.SEMANTIC -> TerminalColors.red(category)
        }
        println("${index + 1}. $coloredCategory ${error.message} (${error.line}:${error.column})")
    }
}

private fun printSupportedFunctions() {
    println(TerminalColors.bold(TerminalColors.cyan("Доступні функції:")))
    SupportedFunctions.all().forEach { function ->
        val parameters = if (function.argumentCount == 1) "x" else "x, y"
        val argumentWord = if (function.argumentCount == 1) "аргумент" else "аргументи"
        println("  ${TerminalColors.green("${function.name}($parameters)")} — " +
            "${function.argumentCount} $argumentWord")
    }
    println("Назви функцій чутливі до регістру.")
}
