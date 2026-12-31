// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.prompt

import java.text.Normalizer

/**
 * Takes login codes and one-time passwords out of a text before it goes to a provider, or where passengers see it. The rest of the text stays.
 *
 * It looks for a word about a code or a password first, in the languages such messages come in, and then hides every number,
 * mix of letters and numbers and link of that message, because it can't tell which of them is the code. So an amount or a
 * date in the same message goes too. That costs little: the person has the message itself. A code that got through could open
 * their account.
 *
 * What people call a code between themselves (of a garage, a door, a parcel shop's voucher) stays, unless the message is about
 * logging in as well.
 */
object LoginCodes {
    const val HIDDEN: String = "[login code, only on the phone]"

    /**
     * [text] without codes. [around] is all that came with it, because a title can say what the number under it is. [alone]: a
     * text that is nothing but such a number is one too, as where the message before it announced it.
     */
    fun hide(text: String, around: String = text, alone: Boolean = false): String {
        if (alone && ALONE.matches(text.trim())) return HIDDEN
        // As code reads a message out: "Examplebank, in Texts, just now: 482913."
        if (!mentions("$around\n$text")) return if (alone) text.replace(READ_OUT, HIDDEN) else text
        return text
            .replace(LINK) { "${it.groupValues[1]}/$MARK" }
            .replace(GIVEN) { m ->
                val token = m.groupValues[2].trimEnd('.', ',', ';', ')')
                if (odd(token)) m.groupValues[1] + MARK + m.groupValues[2].drop(token.length) else m.value
            }
            .replace(MIXED) { if (AMOUNT.matches(it.value)) it.value else MARK }
            .replace(NUMBER) { m -> if (m.value.count(Char::isDigit) >= SHORTEST) MARK else m.value }
            .replace(MARK, HIDDEN)
    }

    /** [text] is about a login code or a password, so that a number in it may be one. */
    fun mentions(text: String): Boolean {
        val t = plain(text)
        return LOGIN.containsMatchIn(t) || CODE.containsMatchIn(EVERYDAY.replace(t, " "))
    }

    /** What stands after "code:" or "code is" and isn't a word. */
    private fun odd(token: String): Boolean = token.any(Char::isDigit) || CAPITALS.matches(token)

    private fun plain(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD).replace(MARKS, "")

    private val MARKS = Regex("\\p{Mn}+")

    /** Stands for a hidden code while the next pattern looks at the text. */
    private const val MARK = "\uE000"
    private const val SHORTEST = 4

    // Letters of other scripts can stand right beside a code ("コードは123456です"), so only Latin ones count as part of it.
    private val NUMBER = Regex("(?<![A-Za-z\\p{Nd}])(?:[A-Z]{1,3}-)?\\p{Nd}+(?:[ .\\u00a0\\u202f-]\\p{Nd}+)*(?![A-Za-z\\p{Nd}])")
    private const val NOTHING_ELSE = "(?:[A-Z]{1,3}-)?(?:\\p{Nd}[ -]?){3,7}\\p{Nd}"
    private val ALONE = Regex("$NOTHING_ELSE\\.?")
    private val READ_OUT = Regex("(?<=: )$NOTHING_ELSE(?=\\.?(?: |$))")
    private val MIXED = Regex(
        "(?<![A-Za-z0-9])(?=[A-Za-z0-9-]*[0-9])(?=[A-Za-z0-9-]*[A-Za-z])" +
                "(?:[A-Za-z0-9]{3,8}(?:-[A-Za-z0-9]{3,8})+|[A-Za-z0-9]{4,16})(?![A-Za-z0-9])",
    )

    /** "10min", "24hours". */
    private val AMOUNT = Regex("[0-9]{1,3}[a-z]+")
    private val GIVEN = Regex("([:\uFF1A=]\\s*|(?<!\\p{L})(?i:is|ist|lautet|est|es|è|é|jest)\\s+)(\\S{4,40})")
    private val CAPITALS = Regex("[A-Z]{4,12}")
    private val LINK = Regex("(?i)((?:https?://)?(?:[a-z0-9-]+\\.)+[a-z]{2,})/\\S+")

    /** Any of [all] as whole words; `*` stands for the rest of a word on that side. */
    private fun words(all: String) = all.trim().split(Regex("\\s*,\\s*")).joinToString("|", "(?<![\\p{L}\\p{N}])(?:", ")(?![\\p{L}\\p{N}])") { w ->
        plain(w).split('*').joinToString("[\\p{L}\\p{N}]*") { Regex.escape(it) }
    }

    private fun parts(all: String) = all.trim().split(Regex("\\s*,\\s*")).joinToString("|") { Regex.escape(plain(it)) }

    private val CODES = words(
        "*code*, *kod*, *koodi*, codigo*, codice*, codul*, cod de, pin, pins, *password*, *passwort*, *kennwort*, mot de passe, contraseña*, " +
                "senha*, palavra-passe, parola*, *wachtwoord*, hasło*, heslo*, *lösenord*, *passord*, *salasana*, jelsz*, şifre*, lozink*, geslo*, " +
                "kata sandi, mật khẩu, mã xác*, mã otp, *tan-*, mtan, smstan, pushtan, ihre tan, die tan",
    ) + "|" + parts(
        // Russian and its neighbours, Greek, Hebrew, Arabic, Persian, Hindi, Bengali, Tamil, Thai, Georgian, Armenian.
        "код, парол, κωδικ, קוד, סיסמ, " +
                "رمز, كود, كلمة المرور, کد, " +
                "कोड, ओटीपी, पासवर्ड, কোড, ওটিপি, " +
                "குறியீடு, รหัส, კოდ, կոդ, " +
                // Japanese, Korean, Chinese.
                "コード, 認証番号, 確認番号, 暗証番号, パスワード, " +
                "인증번호, 인증 번호, 확인번호, 코드, 비밀번호, " +
                "验证码, 驗證碼, 校验码, 动态码, 動態碼, 确认码, 確認碼, " +
                "密码, 密碼, 代码, 代碼",
    )

    /** Said only of getting into an account. */
    private const val LOGINS = "otp*, one-time*, one time*, verification*, verify*, passcode*, login*, log in, log-in, sign in, sign-in, 2fa, authenticat*, " +
            "security code*, *bestätigungscode*, *sicherheitscode*, einmal*, anmelde*, usage unique, connexion, un solo uso, único uso, uso unico, " +
            "iniciar sesión, inicio de sesión, verificac*, verifica*, monouso, eenmalig*, verificatie*, inlog*, doğrulama*, jednorazow*, weryfikac*"

    private const val EVERYDAYS = "garage*, garaje, garagem, door*, gate*, entry, building, lockbox, key box, zip, postal*, postcode*, area, country, dress, " +
            "source, qr, bar, barcode*, promo*, discount*, coupon*, voucher*, gift*, tür*, haustür*, tor*, postleitzahl*, gutschein*, rabatt*, porte, " +
            "portail, immeuble, cadeau, puerta, portal, descuento, regalo, porta, portone, cancello, sconto, fiscale, portão, desconto, deur*, poort, korting*"

    /** The same in one word. */
    private const val COMPOUNDS = "zipcode*, postcode*, barcode*, türcode*, garage*code*, gutschein*code*, rabatt*code*, promo*code*, korting*code*, deurcode*"

    private val CODE = Regex(CODES)
    private val LOGIN = Regex(words(LOGINS))
    private val EVERYDAY = Regex(
        "(?:${words(EVERYDAYS)})[^.!?\\n\\d]{0,12}(?:$CODES)|(?:$CODES)[^.!?\\n\\d]{0,16}(?:${words(EVERYDAYS)})|${words(COMPOUNDS)}",
    )
}
