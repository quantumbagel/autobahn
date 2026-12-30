// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.prompt.LoginCodes
import dev.quantumbagel.autobahn.assistant.prompt.LoginCodes.HIDDEN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A login code that gets out can cost somebody their account, so this has a test of its own. All codes and senders are made up. */
class LoginCodesTest {
    private fun hidden(text: String) = LoginCodes.hide(text, alone = true)

    @Test
    fun theCodeGoesAndTheRestOfTheMessageStays() {
        for ((text, left) in listOf(
            "Your Examplebank verification code is 482913. Don't share it." to "Your Examplebank verification code is $HIDDEN. Don't share it.",
            "482913 is your Chatter code" to "$HIDDEN is your Chatter code",
            "G-482913 is your verification code." to "$HIDDEN is your verification code.",
            "Your code: 482-913" to "Your code: $HIDDEN",
            "Use 48 29 13 to log in" to "Use $HIDDEN to log in",
            "Steamy Guard code: BT7KQ" to "Steamy Guard code: $HIDDEN",
            "Your login code is QWXZT." to "Your login code is $HIDDEN.",
            "Enter A1B2 to sign in" to "Enter $HIDDEN to sign in",
            "Backup code AB12-CD34-EF56" to "Backup code $HIDDEN",
            "Your temporary password is tR7!kew9x and works for 10min" to "Your temporary password is $HIDDEN and works for 10min",
            "Tap to sign in: open https://chat.example/v/AbCdEf now" to "Tap to sign in: open https://chat.example/$HIDDEN now",
        )) assertEquals(left, hidden(text))
    }

    @Test
    fun inTheLanguagesPeopleGetThemIn() {
        for (text in listOf(
            "Ihr Bestätigungscode lautet 482913", "Ihre TAN für die Überweisung: 482913", "482913 ist dein Einmalpasswort",
            "Votre code de connexion est 482913", "Votre mot de passe à usage unique : 482913", "Tu código de verificación es 482913",
            "Su contraseña temporal es 482913", "O seu código é 482913", "A sua senha: 482913", "Il tuo codice è 482913",
            "Je inlogcode is 482913", "Twój kod to 482913", "Jednorazowe hasło: 482913", "Váš ověřovací kód je 482913", "Din kod är 482913",
            "Din engangskode er 482913", "Vahvistuskoodisi on 482913", "Doğrulama kodunuz: 482913", "Tek kullanımlık şifreniz 482913",
            "Codul tău este 482913", "Az ön kódja: 482913", "Kode verifikasi Anda 482913", "Mã xác thực của bạn là 482913",
            "Ваш код: 482913", "Пароль для входа 482913", "Ваш код підтвердження 482913", "Ο κωδικός σας είναι 482913",
            "קוד האימות שלך הוא 482913", "رمز التحقق الخاص بك هو 482913", "رمز التحقق هو ٤٨٢٩١٣", "کد تایید شما ۴۸۲۹۱۳",
            "आपका ओटीपी 482913 है", "आपका कोड ४८२९१३ है", "รหัส OTP ของคุณคือ 482913", "認証コードは482913です", "確認番号：482913",
            "인증번호 [482913]를 입력하세요", "您的验证码是482913，5分钟内有效", "您的驗證碼為482913",
        )) {
            val left = hidden(text)
            assertTrue("$text -> $left", HIDDEN in left)
            assertFalse("$text -> $left", left.replace(HIDDEN, "").count(Char::isDigit) > 1)
        }
    }

    @Test
    fun whatTellsThatItIsOneCanStandBesideIt() {
        assertEquals(HIDDEN, LoginCodes.hide("482913", around = "Your verification code\n482913"))
        assertEquals("a second message with nothing but the number", HIDDEN, hidden("482 913"))
        assertEquals("elsewhere that is a price or a result", "482913", LoginCodes.hide("482913"))
    }

    @Test
    fun otherNumbersStay() {
        for (text in listOf(
            "Dinner at 7:30, 1400 Main Street?", "I'll be there in 10 min, bus 4711", "The garage code is 4471, see you", "Der Türcode ist 4471",
            "Promo code SAVE2027 ends today", "Le code postal est 75011", "Call me: +1 555 0100 199", "https://example.org/a/12345 is worth a read",
        )) assertEquals(text, hidden(text))
        // It can't tell them apart where both are said, and rather hides too much.
        assertFalse("4471" in hidden("The garage code is 4471. Your login code is 482913"))
        assertFalse("482913" in hidden("The garage code is 4471. Your bank code is 482913"))
    }
}
