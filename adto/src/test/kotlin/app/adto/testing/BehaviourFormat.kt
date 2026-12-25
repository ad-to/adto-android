package app.adto.testing

import app.adto.internal.IsoTime
import app.adto.internal.Json
import app.adto.internal.asObject

internal typealias JsonObject = Map<String, Any?>

/** A case that is written wrong: a name the format does not have, or a value of the wrong kind. */
internal class FormatError(message: String) : Exception(message)

/** What a case expected and did not get. */
internal class CaseFailure(message: String) : Exception(message)

internal class BehaviourCase(json: JsonObject) {
    val id = json["id"] as String
    val platforms = (json["platforms"] as List<*>?) ?: listOf("android", "ios")
    val start = json["start"].asObject().orEmpty()
    val steps = (json["steps"] as List<*>).map { it.asObject()!! }
}

/** The shared cases. All of them are checked first, those for other platforms too: a name nobody knows is an error, never skipped. */
internal class BehaviourFile(text: String) {
    private val json = Json.read(text).asObject()!!.also(BehaviourFormat::check)
    val config = json["config"].asObject()!!
    val setups = json["setups"].asObject()!!
    val answers = json["answers"].asObject()!!
    val referrers = json["referrers"].asObject()!!
    val cases = (json["cases"] as List<*>).map { BehaviourCase(it.asObject()!!) }
}

private typealias Check = (value: Any?, at: String) -> Unit

/** The names and values that the README of the cases has. */
internal object BehaviourFormat {
    private fun bad(at: String, what: String): Nothing = throw FormatError("$at: $what")

    private fun check(what: String, good: (Any?) -> Boolean): Check = { value, at -> if (!good(value)) bad(at, "$value is not $what") }

    private val anything: Check = { _, _ -> }
    private val text = check("a text") { it is String && it.isNotEmpty() }
    private val bool = check("true or false") { it is Boolean }
    private val number = check("a whole number") { it is Long }
    private val offset: Check = { value, at -> durationMs(value as? String ?: bad(at, "not a time")) }
    private val duration: Check = { value, at ->
        offset(value, at)
        if (durationMs(value as String) < 0) bad(at, "time goes forward")
    }

    private fun oneOf(vararg names: String) = check("one of ${names.toList()}") { it in names }

    private fun list(item: Check): Check = { value, at ->
        (value as? List<*> ?: bad(at, "not a list")).forEachIndexed { i, x -> item(x, "$at[$i]") }
    }

    /** Any names, each value checked by [item]. */
    private fun map(item: Check): Check = { value, at ->
        (value.asObject() ?: bad(at, "not an object")).forEach { (key, x) -> item(x, "$at.$key") }
    }

    /** Only these names. Those that begin with a "!" have to be there. */
    private fun fields(vararg fields: Pair<String, Check>): Check {
        val checks = fields.associate { (name, check) -> name.removePrefix("!") to check }
        val needed = fields.map { it.first }.filter { it.startsWith("!") }.map { it.drop(1) }
        return { value, at ->
            val given = value.asObject() ?: bad(at, "not an object")
            for ((key, x) in given) (checks[key] ?: bad(at, "unknown name \"$key\""))(x, "$at.$key")
            for (name in needed) if (name !in given) bad(at, "\"$name\" is missing")
        }
    }

    /** The one name that begins with a "$", or null for a plain object. */
    fun matcherOf(value: JsonObject, at: String): String? {
        val name = value.keys.firstOrNull { it.startsWith("$") } ?: return null
        if (value.size != 1) bad(at, "a matcher stands alone")
        return name
    }

    /** A value with matchers anywhere in it. */
    private fun expected(value: Any?, at: String) {
        if (value is List<*>) return list(::expected)(value, at)
        val given = value.asObject() ?: return
        when (val name = matcherOf(given, at)) {
            null -> map(::expected)(given, at)
            "\$absent", "\$present" -> if (given[name] != true) bad(at, "$name takes true")
            "\$save", "\$same" -> text(given[name], at)
            "\$time", "\$day" -> offset(given[name], at)
            "\$count" -> number(given[name], at)
            "\$not" -> Unit
            else -> bad(at, "unknown matcher $name")
        }
    }

    private fun startValue(value: Any?, at: String) {
        if (value is List<*>) return list(::startValue)(value, at)
        val given = value.asObject() ?: return
        when (val name = matcherOf(given, at)) {
            null -> map(::startValue)(given, at)
            "\$time", "\$day" -> offset(given[name], at)
            else -> bad(at, "unknown value $name")
        }
    }

    private fun contents(inner: Check, vararg special: String): Check = contents@{ value, at ->
        if (value is List<*>) return@contents list(inner)(value, at)
        val given = value.asObject() ?: bad(at, "not an object or a list")
        when (val name = matcherOf(given, at)) {
            null -> map(inner)(given, at)
            !in special -> bad(at, "unknown file contents $name")
            "\$text" -> if (given[name] !is String) bad(at, "$name takes a text")
            else -> bool(given[name], at)
        }
    }

    private val files = map(contents(::startValue, "\$text", "\$unreadable", "\$write_fails"))

    private val answerFields = fields(
        "status" to number, "body" to map(anything), "wire" to text, "headers" to map(text),
        "delay" to duration, "offline" to bool, "checks_clock" to bool,
    )
    private val answer: Check = { value, at -> (if (value is List<*>) list(answerFields) else answerFields)(value, at) }

    private val stores = setOf("google_play", "huawei", "samsung", "xiaomi", "vivo")
    private val store = fields("!status" to text, "referrer" to text, "install_begin_ts" to number, "installer" to bool)
    private val referrers = fields(
        "delay" to duration,
        "!stores" to { value, at ->
            map(store)(value, at)
            (value.asObject()!!.keys - stores).firstOrNull()?.let { bad(at, "unknown store $it") }
        },
    )

    private val click = fields("url" to text, "slug" to text, "username" to text, "in_app" to bool, "resolved" to bool)
    private val requests = list(
        fields(
            "!send" to check("\"METHOD /path\"") { it is String && Regex("(GET|POST|PUT|DELETE) /\\S+").matches(it) },
            "body" to ::expected,
            "headers" to ::expected,
        ),
    )
    private val expect = fields(
        "requests" to requests,
        "all_requests" to requests,
        "links" to map(list(click)),
        "installs" to map(list(fields("matched" to bool, "install_id" to text, "claim" to text))),
        "returned" to map { value, at -> if (value != null) click(value, at) },
        "enabled" to bool,
        "files" to map(contents(::expected, "\$text", "\$absent")),
        "referrer_reads" to number,
    )

    private val nothing = fields()
    private val steps: Map<String, Check> = mapOf(
        "launch" to fields(
            "config" to fields("enabled" to bool), "link" to text, "link_twice" to bool,
            "from_recents" to bool, "background" to bool, "process" to oneOf("other"),
        ),
        "close" to nothing,
        "background" to nothing,
        "foreground" to nothing,
        "link" to text,
        "handle_url" to fields("!url" to text, "!as" to text),
        "initial_link" to fields("!as" to text),
        "listen" to fields("links" to text, "installs" to text),
        "set_enabled" to bool,
        "identify" to fields(
            "!customer_id" to text, "name" to text, "email" to text, "phone" to text,
            "gender" to oneOf("female", "male"), "sign_in_method" to text,
        ),
        "logout" to nothing,
        "track_event" to fields("!name" to text, "data" to map(anything), "times" to number),
        "track_conversion" to fields(
            "!revenue" to check("a number or \"NaN\"") { it is Number || it == "NaN" },
            "currency" to text, "event_name" to text, "transaction_id" to text,
            "store" to oneOf("app_store", "play"), "transaction_type" to oneOf("purchase", "refund", "cancel"),
        ),
        "flush" to nothing,
        "wait" to duration,
        "answers" to map { value, at -> if (value != null) answer(value, at) },
        "referrers" to referrers,
        "files" to files,
        "together" to { value, at ->
            list(::step)(value, at)
            for (one in value as List<*>) if (nameOf(one.asObject()!!) !in together) bad(at, "$one cannot share a turn")
        },
        "expect" to expect,
    )
    private val together =
        setOf("launch", "link", "handle_url", "set_enabled", "identify", "logout", "track_event", "track_conversion", "flush")

    /** The one name of a step that says what it does. */
    fun nameOf(step: JsonObject): String = step.keys.firstOrNull { it != "fails" } ?: throw FormatError("a step without a name")

    private fun step(value: Any?, at: String) {
        val step = value.asObject() ?: bad(at, "not an object")
        val name = nameOf(step)
        val check = steps[name] ?: bad(at, "unknown step \"$name\"")
        for (other in step.keys - name) {
            if (other != "fails" || name !in setOf("launch", "set_enabled")) bad(at, "unknown name \"$other\" beside \"$name\"")
            bool(step[other], "$at.$other")
        }
        check(step[name], "$at.$name")
    }

    fun check(file: JsonObject) {
        if (file["format"] != 1L) bad("format", "this runner reads format 1")
        val setups = file["setups"].asObject()?.keys.orEmpty()
        val case = fields(
            "!id" to text, "!topic" to text, "!about" to text, "!source" to list(text), "platforms" to list(oneOf("android", "ios")),
            "native_only" to text,
            "start" to fields(
                "setup" to oneOf(*setups.toTypedArray()), "files" to files, "answers" to map(answer), "referrers" to referrers,
                "server_ahead" to offset,
            ),
            "!steps" to list(::step),
        )
        fields(
            "!format" to number, "about" to text,
            "!config" to fields("!api_key" to text, "!base_url" to text, "!link_root_domain" to text),
            "!setups" to map(files), "!answers" to map(answer), "!referrers" to referrers,
            "!cases" to { value, at -> list { one, where -> case(one, one.asObject()?.get("id") as? String ?: where) }(value, at) },
        )(file, "file")
        val ids = (file["cases"] as List<*>).map { it.asObject()!!["id"] }
        (ids - ids.toSet()).firstOrNull()?.let { bad("$it", "used twice") }
        if (ids.size != ids.toSet().size) bad("cases", "an id is used twice")
    }

    /** `90s`, `-7d`, `1500ms`. */
    fun durationMs(text: String): Long {
        val (count, unit) = Regex("(-?\\d+)(ms|s|m|h|d)").matchEntire(text)?.destructured ?: throw FormatError("\"$text\" is not a time such as 30s or -7d")
        return count.toLong() * mapOf("ms" to 1L, "s" to 1000L, "m" to 60_000L, "h" to 3_600_000L, "d" to 86_400_000L).getValue(unit)
    }
}

/** Compares what a case expects with what happened, and remembers what it saved. */
internal class BehaviourMatcher {
    private val saved = mutableMapOf<Any?, Any?>()

    /** Throws [CaseFailure] when [actual] is not as [expected] says. [nowMs] is the moment that times count from. */
    fun check(expected: Any?, actual: Any?, nowMs: Long, at: String) {
        fun wrong(what: String): Nothing = throw CaseFailure("$at $what")
        val fields = expected.asObject()
        when {
            fields != null -> {
                BehaviourFormat.matcherOf(fields, at)?.let { return match(it, fields[it], actual, nowMs, at) }
                val given = actual.asObject() ?: wrong("is $actual, no object")
                for ((key, value) in fields) {
                    val where = "$at.$key"
                    if (value.asObject()?.containsKey("\$absent") == true) {
                        if (key in given) throw CaseFailure("$where is ${given[key]}, expected none")
                    } else {
                        if (key !in given) throw CaseFailure("$where is missing")
                        check(value, given[key], nowMs, where)
                    }
                }
            }
            expected is List<*> -> {
                val given = actual as? List<*> ?: wrong("is $actual, no list")
                if (given.size != expected.size) wrong("has ${given.size} entries, expected ${expected.size}: $given")
                expected.forEachIndexed { i, value -> check(value, given[i], nowMs, "$at[$i]") }
            }
            else -> if (!same(expected, actual)) wrong("is $actual, expected $expected")
        }
    }

    private fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

    private fun match(matcher: String, value: Any?, actual: Any?, nowMs: Long, at: String) {
        val good = when (matcher) {
            "\$present" -> actual != null
            "\$save" -> (actual != null).also { saved[value] = actual }
            "\$same" -> if (value in saved) same(saved[value], actual) else throw FormatError("$at: nothing was saved as \"$value\"")
            "\$not" -> !same(value, actual)
            "\$count" -> (actual as? List<*>)?.size?.toLong() == value
            "\$day" -> actual == day(nowMs + BehaviourFormat.durationMs(value as String))
            "\$time" -> {
                val time = if (actual is Number) actual.toLong() * 1000 else (actual as? String)?.let { IsoTime.read(it) ?: it.toLongOrNull()?.times(1000) }
                time != null && kotlin.math.abs(time - nowMs - BehaviourFormat.durationMs(value as String)) <= 2000
            }
            else -> throw FormatError("$at: $matcher cannot stand here")
        }
        if (!good) throw CaseFailure("$at is $actual, expected $matcher $value")
    }

    companion object {
        fun day(ms: Long) = IsoTime.write(ms).take(10)
    }
}
