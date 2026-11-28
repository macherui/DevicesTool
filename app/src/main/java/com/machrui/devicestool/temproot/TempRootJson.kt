package com.machrui.devicestool.temproot

/**
 * 极小的 JSON 读写（纯 JVM、零依赖）。
 *
 * 为什么不用 `org.json`：本包的单元测试都跑在**纯 JVM**（没有 Robolectric），
 * android.jar 里的 `org.json` 只是 stub，一调用就 "not mocked"。而链路包的 `pack.json`
 * 与导入清单都必须能在单测里解析 / 生成，所以这里自带一份最小实现。
 *
 * 支持范围（够用就好，不做通用库）：
 *  - 解析：对象 / 数组 / 字符串（含 `\uXXXX` 转义）/ 数字 / true / false / null；
 *  - 生成：同一份模型 → 紧凑 JSON（键顺序按插入顺序，便于人眼比对与断言）。
 *
 * 解析失败一律返回 null（调用方据此报「不是合法 JSON」），绝不抛异常。
 */
object TempRootJson {

    /** JSON 值。 */
    sealed interface Value {

        /** 对象；[fields] 保留插入顺序。 */
        data class Obj(val fields: Map<String, Value>) : Value

        /** 数组。 */
        data class Arr(val items: List<Value>) : Value

        /** 字符串。 */
        data class Str(val value: String) : Value

        /** 数字（整数也走 Double，取用时再转）。 */
        data class Num(val value: Double) : Value

        /** 布尔。 */
        data class Bool(val value: Boolean) : Value

        /** null。 */
        data object Null : Value
    }

    // ------------------------------------------------------------------ 读

    /** 解析整段文本；结构非法返回 null。 */
    fun parse(text: String): Value? {
        val parser = Parser(text)
        return try {
            val value = parser.readValue()
            parser.skipWhitespace()
            if (parser.index != text.length) null else value
        } catch (t: Throwable) {
            null
        }
    }

    /** 解析成对象字段表；不是合法 JSON 对象返回 null。 */
    fun parseObject(text: String): Map<String, Value>? = parse(text)?.objectOrNull()

    // ------------------------------------------------------------------ 写

    /** 生成紧凑 JSON。 */
    fun write(value: Value): String {
        val builder = StringBuilder()
        writeTo(builder, value)
        return builder.toString()
    }

    private fun writeTo(builder: StringBuilder, value: Value) {
        when (value) {
            is Value.Obj -> {
                builder.append('{')
                var first = true
                value.fields.forEach { (key, item) ->
                    if (!first) builder.append(',')
                    first = false
                    writeString(builder, key)
                    builder.append(':')
                    writeTo(builder, item)
                }
                builder.append('}')
            }

            is Value.Arr -> {
                builder.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) builder.append(',')
                    writeTo(builder, item)
                }
                builder.append(']')
            }

            is Value.Str -> writeString(builder, value.value)
            is Value.Num -> {
                val number = value.value
                if (number.isFinite() && number == Math.floor(number) &&
                    Math.abs(number) < 9.0E15
                ) {
                    builder.append(number.toLong())
                } else {
                    builder.append(number)
                }
            }

            is Value.Bool -> builder.append(if (value.value) "true" else "false")
            is Value.Null -> builder.append("null")
        }
    }

    private fun writeString(builder: StringBuilder, text: String) {
        builder.append('"')
        text.forEach { ch ->
            when (ch) {
                '"' -> builder.append("\\\"")
                '\\' -> builder.append("\\\\")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> if (ch < ' ') {
                    builder.append("\\u").append(String.format("%04x", ch.code))
                } else {
                    builder.append(ch)
                }
            }
        }
        builder.append('"')
    }

    // ------------------------------------------------------------------ 便捷构造

    fun obj(vararg pairs: Pair<String, Value>): Value = Value.Obj(linkedMapOf(*pairs))

    fun arr(items: List<Value>): Value = Value.Arr(items)

    fun str(value: String): Value = Value.Str(value)

    fun num(value: Long): Value = Value.Num(value.toDouble())

    fun bool(value: Boolean): Value = Value.Bool(value)

    // ------------------------------------------------------------------ 递归下降

    private class Parser(private val text: String) {

        var index: Int = 0
            private set

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun readValue(): Value {
            skipWhitespace()
            require(index < text.length) { "unexpected end" }
            return when (val ch = text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> Value.Str(readString())
                't' -> readLiteral("true", Value.Bool(true))
                'f' -> readLiteral("false", Value.Bool(false))
                'n' -> readLiteral("null", Value.Null)
                else -> {
                    require(ch == '-' || ch.isDigit()) { "unexpected char: " + ch }
                    readNumber()
                }
            }
        }

        private fun readObject(): Value {
            index++ // {
            val fields = LinkedHashMap<String, Value>()
            skipWhitespace()
            if (peek() == '}') {
                index++
                return Value.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                require(peek() == ':') { "expected ':'" }
                index++
                fields[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return Value.Obj(fields)
                    }

                    else -> throw IllegalArgumentException("expected ',' or '}'")
                }
            }
        }

        private fun readArray(): Value {
            index++ // [
            val items = ArrayList<Value>()
            skipWhitespace()
            if (peek() == ']') {
                index++
                return Value.Arr(items)
            }
            while (true) {
                items += readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return Value.Arr(items)
                    }

                    else -> throw IllegalArgumentException("expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            require(peek() == '"') { "expected string" }
            index++
            val builder = StringBuilder()
            while (true) {
                require(index < text.length) { "unterminated string" }
                val ch = text[index++]
                when {
                    ch == '"' -> return builder.toString()
                    ch == '\\' -> {
                        require(index < text.length) { "unterminated escape" }
                        when (val escaped = text[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                require(index + 4 <= text.length) { "bad \\u escape" }
                                val hex = text.substring(index, index + 4)
                                index += 4
                                builder.append(hex.toInt(16).toChar())
                            }

                            else -> throw IllegalArgumentException("bad escape: " + escaped)
                        }
                    }

                    else -> builder.append(ch)
                }
            }
        }

        private fun readNumber(): Value {
            val start = index
            if (peek() == '-') index++
            while (index < text.length) {
                val ch = text[index]
                if (ch.isDigit() || ch == '.' || ch == 'e' || ch == 'E' || ch == '+' || ch == '-') {
                    index++
                } else {
                    break
                }
            }
            val raw = text.substring(start, index)
            return Value.Num(raw.toDouble())
        }

        private fun readLiteral(literal: String, value: Value): Value {
            require(text.startsWith(literal, index)) { "expected " + literal }
            index += literal.length
            return value
        }

        private fun peek(): Char = if (index < text.length) text[index] else '\u0000'
    }
}

// ---------------------------------------------------------------------- 取值扩展
// 刻意做成**顶层**扩展（不是 object 内部的成员扩展）：包内任何文件都能直接
// `fields["x"]?.stringOrNull()`，不必写 with(TempRootJson) { ... }。

/** 取对象字段表；不是对象返回 null。 */
fun TempRootJson.Value.objectOrNull(): Map<String, TempRootJson.Value>? =
    (this as? TempRootJson.Value.Obj)?.fields

/** 取字符串；不是字符串返回 null。 */
fun TempRootJson.Value.stringOrNull(): String? = (this as? TempRootJson.Value.Str)?.value

/** 取整数（12 / 12.0 都接受）；不是数字或不是整数返回 null。 */
fun TempRootJson.Value.intOrNull(): Int? {
    val number = (this as? TempRootJson.Value.Num)?.value ?: return null
    val long = number.toLong()
    if (long.toDouble() != number) return null
    if (long < Int.MIN_VALUE || long > Int.MAX_VALUE) return null
    return long.toInt()
}

/** 取长整数。 */
fun TempRootJson.Value.longOrNull(): Long? {
    val number = (this as? TempRootJson.Value.Num)?.value ?: return null
    return number.toLong()
}

/** 取布尔。 */
fun TempRootJson.Value.booleanOrNull(): Boolean? = (this as? TempRootJson.Value.Bool)?.value

/** 取字符串数组（数组里非字符串的元素会被跳过）；不是数组返回 null。 */
fun TempRootJson.Value.stringListOrNull(): List<String>? {
    val items = (this as? TempRootJson.Value.Arr)?.items ?: return null
    return items.mapNotNull { it.stringOrNull() }
}
