// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.gate

/**
 * Apps that hold money or keys: banks, cards, brokers, password managers, code generators. Android doesn't say what an app is for, so
 * they are told by their name and package. They ask before the first use, also when the person named them. Some will be missed; what an
 * app shows then decides ([dev.quantumbagel.autobahn.assistant.tools.AppActionTool]: a password or payment field asks again).
 */
internal object SensitiveApps {
    private fun words(all: String) = Regex("(^|[^a-z0-9])(${all.trim().split(Regex("[|\\s]*\\n\\s*")).joinToString("|")})([^a-z0-9]|$)")

    private val WORD = words(
        """(e|net|mobile|online|commerz|deutsche ?|post|volks|raiffeisen|santander|neo|first|national)?bank(ing|a|o|en)?|sparkasse|banque|banco|bancorp|bofa|credit ?union|credit|pay|payment|payments|wallet
        cash ?app|cash|invest(ing|ments?)?|broker(age)?|trading|trades?|crypto|bitcoin|password|passwords|passcode|authenticator|2fa|otp|tax|taxes|insurance|versicherung""",
    )

    /** Names that say nothing by themselves. */
    private val BRAND = words(
        """chase|wells ?fargo(mobile)?|capital ?one|citi(bank|mobile)?|n26|number26|nubank|nu|sofi|amex|american ?express|usaa|ibkr|interactive ?brokers|atws|trade ?republic|traderepublic|pnc|truist|td ?bank|us ?bank|ally|discover ?(card|financial)?
        hsbc|barclays|barclaycard|lloyds|natwest|santander|nationwide|monzo|starling|revolut|wise|transferwise|klarna|affirm|afterpay|chime|varo|current|dave|earnin|paypal|venmo|zelle|skrill|neteller|payoneer|western ?union|moneygram|remitly
        robinhood|fidelity|schwab|vanguard|e-?trade|webull|etoro|degiro|scalable( ?capital)?|coinbase|binance|kraken|metamask|crypto\\.com|gemini ?exchange|trezor|ledger ?live|phantom|exodus
        ing|dkb|comdirect|commerzbanking|postbank|consorsbank|bunq|abn ?amro|rabobank|bnp ?paribas|soci[e\u00e9]t[e\u00e9] ?g[e\u00e9]n[e\u00e9]rale|cr[e\u00e9]dit ?(agricole|mutuel)|boursorama|boursobank|bbva|caixabank|sabadell|unicredit|intesa ?sanpaolo|fineco|ita[u\u00fa]|bradesco|picpay|mercado ?pago
        1password|onepassword|bitwarden|lastpass|dashlane|keeper|nordpass|roboform|enpass|keepass[a-z0-9]*|proton ?pass|authy|aegis|duo( ?mobile)?|okta( ?verify)?|yubico|turbotax|intuit|credit ?karma|experian""",
    )
    private val INSIDE = Regex("paypal|venmo|wallet|banking|mobilebank|bitwarden|lastpass|1password|authenticator|coinbase|password|\\.pass$|traderepublic|capitalone|wellsfargo|americanexpress")

    /** Apps in which a button nobody knows can order, book or send at once. */
    private val RISKY = words(
        """shop(ping|ify)?|store|market(place)?|amazon|ebay|etsy|walmart|target|aliexpress|temu|shein|zalando|otto|ikea|costco|best ?buy|instacart|doordash|grubhub|uber( ?eats)?|ubercab|lyft|bolt|free ?now|grab|gojek|didi|lieferando|deliveroo|just ?eat|wolt|glovo
        airbnb|booking|expedia|hotels?|vrbo|kayak|trainline|omio|flixbus|bahn|ticketmaster|eventbrite|stubhub|messenger|whatsapp|telegram|signal|discord|slack|teams|wechat|line|viber|skype|snapchat|instagram|tiktok|twitter|threads|reddit|facebook|tinder|bumble|hinge
        chat[a-z]*|messag(es?|ing)|sms|mail|gmail|outlook""",
    )

    private fun of(packageName: String, label: String) = listOf(packageName.lowercase(), label.lowercase())

    fun matches(packageName: String, label: String): Boolean = of(packageName, label).any { WORD.containsMatchIn(it) || BRAND.containsMatchIn(it) || INSIDE.containsMatchIn(it) }

    fun risky(packageName: String, label: String): Boolean = matches(packageName, label) || of(packageName, label).any(RISKY::containsMatchIn)
}
