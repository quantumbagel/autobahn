// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.expr.ExprProblem.Kind

/**
 * Text to tree, by the grammar of vehicle/README.md ("Expressions"):
 *
 * ```text
 * expr := or;  or := and ("or" and)*;  and := not ("and" not)*;  not := "not" not | cmp
 * cmp  := sum (("<" | "<=" | ">" | ">=" | "==" | "!=") sum)?;  sum := term (("+" | "-") term)*
 * term := unary (("*" | "/") unary)*;  unary := "-" unary | atom
 * atom := number unit? | name | fn "(" expr ("," expr)* ")" | "(" expr ")" | park | reverse | neutral | drive | true | false
 * ```
 *
 * A unit follows its number directly or after spaces (`60 mph`, `47%`, `3 °C`); `km/h` is written without spaces. Names are
 * not resolved here ([ExprChecker] does that), but a function's number of arguments and the limits ([ExprLimits]) are.
 * Total: any text gives a tree or the first problem, with its position; nothing throws.
 */
object ExprParser {

    fun parse(text: String): ExprResult<ExprNode> {
        if (text.length > ExprLimits.MAX_CHARS) {
            return failed(Kind.LIMIT, ExprLimits.MAX_CHARS, "That is ${text.length} characters. Shorten it to ${ExprLimits.MAX_CHARS} or fewer.")
        }
        if (text.isBlank()) return failed(Kind.EMPTY, 0, "Nothing is written yet. Try something like fuel_level.")
        return try {
            val tree = Parser(Lexer(text).tokens()).expression()
            limitProblem(tree)?.let { ExprResult.Failed(listOf(it)) } ?: ExprResult.Ok(tree)
        } catch (stop: Stop) {
            ExprResult.Failed(listOf(stop.problem))
        }
    }

    private fun failed(kind: Kind, at: Int, words: String) = ExprResult.Failed(listOf(ExprProblem(at, words, kind)))

    private fun limitProblem(tree: ExprNode): ExprProblem? {
        val nodes = size(tree)
        if (nodes > ExprLimits.MAX_NODES) {
            return ExprProblem(
                0,
                "That has $nodes parts. Use ${ExprLimits.MAX_NODES} or fewer. Each number, name, operator and function counts as one.",
                Kind.LIMIT,
            )
        }
        val depth = depth(tree)
        if (depth > ExprLimits.MAX_DEPTH) {
            return ExprProblem(0, "That is $depth levels deep. Simplify it to ${ExprLimits.MAX_DEPTH} levels or fewer.", Kind.LIMIT)
        }
        return null
    }

    private fun size(node: ExprNode): Int = 1 + node.children.sumOf { size(it) }

    private fun depth(node: ExprNode): Int = 1 + (node.children.maxOfOrNull { depth(it) } ?: 0)
}

/** Ends parsing with [problem]; caught in [ExprParser.parse], never seen outside. No stack trace: it is not an error. */
private class Stop(val problem: ExprProblem) : RuntimeException(problem.words, null, false, false)

private fun stop(at: Int, words: String, kind: Kind = Kind.SYNTAX): Stop = Stop(ExprProblem(at, words, kind))

private enum class Tok { NUMBER, NAME, PLUS, MINUS, STAR, SLASH, LPAREN, RPAREN, COMMA, LT, LE, GT, GE, EQ, NE, PERCENT, END }

private class Token(val kind: Tok, val text: String, val at: Int) {
    val end: Int get() = at + text.length

    /** The token in a sentence: "'+'", "the end". */
    val words: String get() = if (kind == Tok.END) "the end" else "'$text'"
}

private const val OPERATORS = "+ - * / < <= > >= == != and or"

private class Lexer(private val text: String) {
    private var i = 0

    fun tokens(): List<Token> {
        val out = ArrayList<Token>()
        while (true) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) {
                out += Token(Tok.END, "", text.length)
                return out
            }
            out += next()
        }
    }

    private fun digit(at: Int): Boolean = at < text.length && text[at] in '0'..'9'

    private fun nameChar(at: Int): Boolean = at < text.length && text[at].let { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }

    private fun next(): Token {
        val start = i
        val c = text[i]
        return when {
            digit(i) || c == '.' && digit(i + 1) -> number()
            c in 'a'..'z' || c in 'A'..'Z' || c == '_' -> {
                while (nameChar(i)) i++
                Token(Tok.NAME, text.substring(start, i), start)
            }
            // The degree sign with its letter is one word, a unit's: °C or °F.
            c == '°' && i + 1 < text.length && text[i + 1] in "CF" -> {
                i += 2
                Token(Tok.NAME, text.substring(start, i), start)
            }
            else -> symbol()
        }
    }

    private fun number(): Token {
        val start = i
        while (digit(i)) i++
        if (i < text.length && text[i] == '.') {
            i++
            if (!digit(i)) throw stop(i - 1, "Write digits after the '.', such as 2.5.")
            while (digit(i)) i++
        }
        return Token(Tok.NUMBER, text.substring(start, i), start)
    }

    private fun symbol(): Token {
        val start = i
        val two = when (text.substring(i, minOf(i + 2, text.length))) {
            "<=" -> Tok.LE
            ">=" -> Tok.GE
            "==" -> Tok.EQ
            "!=" -> Tok.NE
            else -> null
        }
        if (two != null) {
            i += 2
            return Token(two, text.substring(start, i), start)
        }
        val one = when (text[i]) {
            '+' -> Tok.PLUS
            '-' -> Tok.MINUS
            '*' -> Tok.STAR
            '/' -> Tok.SLASH
            '(' -> Tok.LPAREN
            ')' -> Tok.RPAREN
            ',' -> Tok.COMMA
            '<' -> Tok.LT
            '>' -> Tok.GT
            '%' -> Tok.PERCENT
            else -> null
        }
        if (one != null) {
            i++
            return Token(one, text.substring(start, i), start)
        }
        val shown = String(Character.toChars(text.codePointAt(start)))
        throw stop(
            start,
            when (shown) {
                "=" -> "Use == to compare two values."
                "!" -> "Use != to compare two values, or write not."
                "&" -> "Write and instead of '&'."
                "|" -> "Write or instead of '|'."
                "°" -> "Write the degree sign with its letter, as °C or °F, right after a number."
                "×" -> "Write * to multiply."
                "÷" -> "Write / to divide."
                "−" -> "Write - to subtract."
                else -> "'$shown' isn't allowed here. Use names, numbers, units, brackets, commas and these operators: $OPERATORS."
            },
        )
    }
}

private class Parser(private val tokens: List<Token>) {
    private var p = 0

    private fun peek(ahead: Int = 0): Token = tokens[minOf(p + ahead, tokens.lastIndex)]

    private fun advance(): Token = tokens[p].also { if (p < tokens.lastIndex) p++ }

    private fun isWord(t: Token, word: String): Boolean = t.kind == Tok.NAME && t.text == word

    fun expression(): ExprNode {
        val tree = or()
        val t = peek()
        if (t.kind != Tok.END) {
            throw stop(
                t.at,
                when (t.kind) {
                    Tok.RPAREN -> "This ')' has no '(' before it. Remove it or add the '('."
                    Tok.PERCENT -> unitPlacement(ExprUnit.PERCENT)
                    Tok.COMMA -> "A comma only separates the values of a function, as in min(a, b)."
                    else -> "Add an operator, such as + or and, before ${t.words}."
                },
            )
        }
        return tree
    }

    private fun or(): ExprNode {
        var left = and()
        while (isWord(peek(), "or")) {
            val op = advance()
            left = ExprNode.Binary(BinaryOp.OR, left, and(), op.at)
        }
        return left
    }

    private fun and(): ExprNode {
        var left = not()
        while (isWord(peek(), "and")) {
            val op = advance()
            left = ExprNode.Binary(BinaryOp.AND, left, not(), op.at)
        }
        return left
    }

    private fun not(): ExprNode {
        if (!isWord(peek(), "not")) return comparison()
        val op = advance()
        return ExprNode.Not(not(), op.at)
    }

    private fun comparisonOp(kind: Tok): BinaryOp? = when (kind) {
        Tok.LT -> BinaryOp.LT
        Tok.LE -> BinaryOp.LE
        Tok.GT -> BinaryOp.GT
        Tok.GE -> BinaryOp.GE
        Tok.EQ -> BinaryOp.EQ
        Tok.NE -> BinaryOp.NE
        else -> null
    }

    private fun comparison(): ExprNode {
        val left = sum()
        val op = comparisonOp(peek().kind) ?: return left
        val at = advance().at
        val node = ExprNode.Binary(op, left, sum(), at)
        val again = peek()
        if (comparisonOp(again.kind) != null) {
            throw stop(again.at, "Compare two values at a time. Write a < b and b < c, not a < b < c.")
        }
        return node
    }

    private fun sum(): ExprNode {
        var left = term()
        while (true) {
            val op = when (peek().kind) {
                Tok.PLUS -> BinaryOp.PLUS
                Tok.MINUS -> BinaryOp.MINUS
                else -> return left
            }
            val at = advance().at
            left = ExprNode.Binary(op, left, term(), at)
        }
    }

    private fun term(): ExprNode {
        var left = unary()
        while (true) {
            val op = when (peek().kind) {
                Tok.STAR -> BinaryOp.TIMES
                Tok.SLASH -> BinaryOp.DIV
                else -> return left
            }
            val at = advance().at
            left = ExprNode.Binary(op, left, unary(), at)
        }
    }

    private fun unary(): ExprNode {
        if (peek().kind != Tok.MINUS) return atom()
        val op = advance()
        return ExprNode.Negate(unary(), op.at)
    }

    private fun atom(): ExprNode {
        val t = peek()
        return when (t.kind) {
            Tok.NUMBER -> {
                advance()
                val amount = t.text.toDouble()
                if (!amount.isFinite()) throw stop(t.at, "${t.text.take(12)}… is too large. Use a smaller number.")
                ExprNode.Literal(amount, unitAfter(), t.at)
            }
            Tok.LPAREN -> {
                advance()
                val inner = or()
                val close = peek()
                if (close.kind != Tok.RPAREN) throw stop(close.at, "Add a ')' to close the '(' at character ${t.at + 1}.")
                advance()
                inner
            }
            Tok.NAME -> name(advance())
            Tok.PERCENT -> throw stop(t.at, unitPlacement(ExprUnit.PERCENT))
            Tok.END -> throw stop(t.at, "The end comes too soon. Write a value after the last operator.")
            else -> throw stop(t.at, "Write a value here instead of ${t.words}.")
        }
    }

    private fun name(t: Token): ExprNode {
        val word = t.text
        val gear = ExprNames.GEARS[word]
        val unit = ExprUnit.parse(word)
        val function = ExprFunction.of(word)
        return when {
            word == "true" -> ExprNode.Bool(true, t.at)
            word == "false" -> ExprNode.Bool(false, t.at)
            gear != null -> ExprNode.GearLiteral(gear, t.at)
            word == "and" || word == "or" || word == "not" -> throw stop(t.at, "Write a value before '$word'.")
            peek().kind == Tok.LPAREN -> call(t)
            function != null -> throw stop(t.at, "$word is a function. ${function.usage}")
            unit != null -> throw stop(t.at, unitPlacement(unit))
            else -> ExprNode.Name(word, t.at)
        }
    }

    private fun call(t: Token): ExprNode {
        val function = ExprFunction.of(t.text)
            ?: throw stop(t.at, "'${t.text}' isn't a function. The functions are ${ExprFunction.NAMES.joinToString(", ")}.")
        val open = advance()
        if (peek().kind == Tok.RPAREN) throw stop(peek().at, function.usage)
        val args = ArrayList<ExprNode>()
        args += or()
        while (peek().kind == Tok.COMMA) {
            advance()
            args += or()
        }
        val close = peek()
        if (close.kind != Tok.RPAREN) {
            throw stop(close.at, "Add ',' between the values of ${function.wireName}( or a ')' to close it. It opens at character ${open.at + 1}.")
        }
        advance()
        if (args.size < function.minArgs || args.size > function.maxArgs) throw stop(t.at, function.usage)
        return ExprNode.Call(function, args, t.at)
    }

    /** The unit right after a number, if one is there: `%`, a unit's word, or `km/h` written without spaces. */
    private fun unitAfter(): ExprUnit? {
        val t = peek()
        if (t.kind == Tok.PERCENT) {
            advance()
            return ExprUnit.PERCENT
        }
        if (t.kind != Tok.NAME) return null
        val slash = peek(1)
        val h = peek(2)
        if (t.text == "km" && slash.kind == Tok.SLASH && slash.at == t.end && isWord(h, "h") && h.at == slash.end) {
            repeat(3) { advance() }
            return ExprUnit.KMH
        }
        val unit = ExprUnit.parse(t.text)
        if (unit != null) {
            advance()
            return unit
        }
        if (t.text in ExprNames.KEYWORDS) return null
        throw stop(t.at, "'${t.text}' isn't a unit. Use one of ${ExprUnit.SYMBOLS}, or add an operator before it.")
    }

    private fun unitPlacement(unit: ExprUnit): String = "'${unit.symbol}' is a unit. Write it right after a number, such as ${example(unit)}."

    private fun example(unit: ExprUnit): String = when (unit) {
        ExprUnit.MPH -> "60 mph"
        ExprUnit.KMH -> "100 km/h"
        ExprUnit.PERCENT -> "20 %"
        ExprUnit.MI -> "40 mi"
        ExprUnit.KM -> "60 km"
        ExprUnit.MIN -> "15 min"
        ExprUnit.CELSIUS -> "3 °C"
        ExprUnit.FAHRENHEIT -> "40 °F"
    }
}
