// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core

/**
 * The result of reading untrusted text (a stored screen, a compatibility table, an import). Expected failures are a
 * value with a sentence a person can act on, never an exception escaping to the caller.
 */
sealed interface Parsed<out T> {
    data class Ok<T>(val value: T) : Parsed<T>

    data class Invalid(val reason: String) : Parsed<Nothing>

    fun valueOrNull(): T? = (this as? Ok<T>)?.value
}
