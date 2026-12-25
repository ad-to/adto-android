package app.adto.internal

/** `Name(field=value, …)` with the fields that have a value. */
internal fun describe(name: String, fields: List<Pair<String, Any?>>): String =
    fields.filter { (_, value) -> value != null }.joinToString(prefix = "$name(", postfix = ")") { (key, value) -> "$key=$value" }
