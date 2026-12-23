package com.libreproject.core.model.testing

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import java.lang.reflect.Modifier

/**
 * What the bundled engine accepts, from LibreOffice's own command definitions
 * (`uno-contract.tsv`, built by `scripts/generate-uno-contract.py`).
 *
 * The engine reports nothing when a command does not exist in the open application or when an
 * argument has the wrong name or type: it silently ignores it. These checks make that a test failure.
 */
object UnoContract {

    /** Argument types `JsonToPropertyValues` (LibreOffice `comphelper`) converts; it drops any other. */
    val ENGINE_JSON_TYPES: Set<String> = setOf(
        "string", "boolean", "float", "long", "short", "unsigned short",
        "int64", "int32", "int16", "uint64", "uint32", "uint16",
    )

    /** Every `UnoCommand` constant: the value class compiles each one to a static string field. */
    val commandConstants: Map<String, UnoCommand> by lazy {
        UnoCommand::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .associate { field ->
                field.isAccessible = true
                field.name to UnoCommand(field.get(null) as String)
            }
    }

    /** Whole-item arguments the engine also accepts as a plain integer. */
    private val STRUCT_SENT_AS_INT = setOf("TabBgColor")

    private class Definition(val apps: String, val arguments: Map<String, String>)

    private val definitions: Map<String, List<Definition>> by lazy {
        val table = checkNotNull(UnoContract::class.java.getResourceAsStream("/uno-contract.tsv")) {
            "uno-contract.tsv is missing"
        }
        table.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }
                .map { it.split('\t') }
                .groupBy(
                    keySelector = { it[0] },
                    valueTransform = { (_, apps, arguments) ->
                        Definition(
                            apps = apps,
                            arguments = arguments.split(',').filter { it.isNotEmpty() }
                                .associate { it.substringBefore(':') to it.substringAfter(':') },
                        )
                    },
                )
        }
    }

    /** True when some application of the engine runs [command]. */
    fun runsSomewhere(command: UnoCommand): Boolean = definitionsOf(command).isNotEmpty()

    /** Why the engine would ignore [command] with [args] in a [family] document, or null if it runs. */
    fun violation(
        family: DocumentFamily,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
    ): String? {
        val app = family.appLetter()
        val matching = definitionsOf(command).filter { app in it.apps }
        if (matching.isEmpty()) return "${command.command} does not run in $family"
        val accepted = matching.flatMap { it.arguments.entries }.associate { it.key to it.value }
        val problems = args.mapNotNull { (name, value) ->
            val type = accepted[name]
            when {
                type == null -> "unknown argument $name (accepted: ${accepted.keys})"
                !value.fits(name, type) -> "argument $name is $type, sent as $value"
                else -> null
            }
        }
        return problems.takeIf { it.isNotEmpty() }
            ?.joinToString(prefix = "${command.command} in $family: ")
    }

    /** `.uno:BasicShapes.rectangle` is the `BasicShapes` command with a shape name attached. */
    private fun definitionsOf(command: UnoCommand): List<Definition> {
        val name = command.command.removePrefix(".uno:").substringBefore('.')
        return definitions[".uno:$name"].orEmpty()
    }

    private fun UnoArgValue.fits(name: String, type: String): Boolean = when (this) {
        is UnoArgValue.Str -> type == "string"
        is UnoArgValue.Bool -> type == "bool"
        is UnoArgValue.Float64 -> type == "float"
        is UnoArgValue.Int32, is UnoArgValue.UnsignedInt32 ->
            type == "int" || (type == "struct" && name in STRUCT_SENT_AS_INT)
    }

    private fun DocumentFamily.appLetter(): Char = when (this) {
        DocumentFamily.WRITER -> 'w'
        DocumentFamily.CALC -> 'c'
        DocumentFamily.IMPRESS -> 'i'
        DocumentFamily.DRAW -> 'd'
        DocumentFamily.MATH -> 'm'
        DocumentFamily.BASE -> error("Base has no engine document")
    }
}
